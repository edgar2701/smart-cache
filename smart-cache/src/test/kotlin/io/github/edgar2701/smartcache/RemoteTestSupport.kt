// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import com.github.benmanes.caffeine.cache.Ticker
import glide.api.models.exceptions.TimeoutException
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.L2StoreException
import io.github.edgar2701.smartcache.internal.OutageGate
import io.github.edgar2701.smartcache.internal.RequestLimiter
import io.github.edgar2701.smartcache.internal.ValueCodec
import io.github.edgar2701.smartcache.internal.awaitGlide
import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.future.future
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.util.ResourceBundle
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KType
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The operations of [L2Store], to program failures and hooks. */
internal enum class L2Op { GET, SET, DELETE, PROBE }

/** One call to [InMemoryL2Store.set]. [written] is false when `NX` found a value. */
internal class SetCall(
    val key: String,
    val value: ByteArray,
    val ttl: Duration,
    val onlyIfAbsent: Boolean,
    val written: Boolean,
)

/**
 * An [L2Store] in memory, for tests. It keeps the very `ByteArray` instances it receives, records every call in order,
 * fails when told to (after recording the attempt) and lets a test stop in each operation with a hook.
 */
internal class InMemoryL2Store : L2Store {
    private val data = ConcurrentHashMap<String, ByteArray>()

    /** Every call as `GET key`, `SET key`, `SET-NX key`, `DEL key` or `PROBE`, in order. */
    val events = CopyOnWriteArrayList<String>()
    val setCalls = CopyOnWriteArrayList<SetCall>()
    private val getCounter = AtomicInteger()
    private val closeCounter = AtomicInteger()
    val gets: Int get() = getCounter.get()
    val closeCalls: Int get() = closeCounter.get()

    /** Runs at the start of each operation, before a programmed failure: a test stops the operation here. */
    var hook: suspend (op: L2Op, key: String) -> Unit = { _, _ -> }

    /**
     * Runs after an operation was applied to the data and before it returns: a test lets another coroutine run in the
     * window between the effect of the operation and what its caller does next.
     */
    var afterOp: suspend (op: L2Op, key: String) -> Unit = { _, _ -> }

    private val failures = ConcurrentHashMap<L2Op, Throwable>()

    /**
     * Makes every later [op] fail with [error] until [stopFailing]. By default, as when Valkey does not answer: an
     * [L2StoreException] that is [L2StoreException.unavailable].
     */
    fun failAll(
        op: L2Op,
        error: Throwable = unavailable(),
    ) {
        failures[op] = error
    }

    fun stopFailing(op: L2Op) {
        failures.remove(op)
    }

    /** The bytes under [key] without recording a call. */
    fun peek(key: String): ByteArray? = data[key]

    /** Seeds [key] without recording a call. */
    fun seed(
        key: String,
        bytes: ByteArray,
    ) {
        data[key] = bytes
    }

    val keys: Set<String> get() = data.keys.toSet()

    private suspend fun enter(
        op: L2Op,
        key: String,
    ) {
        hook(op, key)
        failures[op]?.let { throw it }
    }

    override suspend fun get(key: String): ByteArray? {
        getCounter.incrementAndGet()
        events += "GET $key"
        enter(L2Op.GET, key)
        return data[key].also { afterOp(L2Op.GET, key) }
    }

    override suspend fun set(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
    ): Boolean {
        events += if (onlyIfAbsent) "SET-NX $key" else "SET $key"
        enter(L2Op.SET, key)
        val written =
            if (onlyIfAbsent) {
                data.putIfAbsent(key, value) == null
            } else {
                data[key] = value
                true
            }
        setCalls += SetCall(key, value, ttl, onlyIfAbsent, written)
        afterOp(L2Op.SET, key)
        return written
    }

    /** As [set]; a value that is no longer current is not sent, so nothing is recorded. */
    override suspend fun setLoaded(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
        isCurrent: () -> Boolean,
    ): Boolean = isCurrent() && set(key, value, ttl, onlyIfAbsent)

    override suspend fun delete(key: String) {
        events += "DEL $key"
        enter(L2Op.DELETE, key)
        data.remove(key)
        afterOp(L2Op.DELETE, key)
    }

    override suspend fun probe() {
        events += "PROBE"
        enter(L2Op.PROBE, "")
    }

    override suspend fun close() {
        closeCounter.incrementAndGet()
    }

    /** Every operation that [failAll] made fail, and every probe, fails no more: Valkey answers again. */
    fun recover() {
        failures.clear()
    }

    /** Makes every operation fail as when Valkey does not answer, the probe included. */
    fun goDown() {
        L2Op.values().forEach { failAll(it) }
    }

    companion object {
        /** A failure of a Valkey that does not answer (a timeout or a lost connection). */
        fun unavailable(reason: String = "TimeoutException") = L2StoreException(reason, unavailable = true)

        /** A failure of an order that Valkey refused (permissions or data). */
        fun rejected(reason: String = "RequestException") = L2StoreException(reason, unavailable = false)
    }
}

/**
 * [inner] behind a [RequestLimiter], as `GlideL2Store` is: it has its order per key, and a failure without answer is a
 * timeout of GLIDE. The `hook` of [inner] holds a request that was already handed over.
 */
internal class LimitedL2Store(
    private val inner: InMemoryL2Store,
) : L2Store by inner {
    private val limiter = RequestLimiter()

    /** [order] as the future GLIDE would return. */
    private fun <T> handOver(
        context: CoroutineContext,
        order: suspend () -> T,
    ): CompletableFuture<T> =
        CoroutineScope(context).future(start = CoroutineStart.UNDISPATCHED) {
            try {
                order()
            } catch (failure: L2StoreException) {
                if (failure.unavailable) throw TimeoutException("no answer")
                throw failure
            }
        }

    private suspend fun <T> send(
        writes: String?,
        order: suspend () -> T,
    ): T {
        val context = currentCoroutineContext().minusKey(Job)
        return awaitGlide(limiter.send(writes) { handOver(context, order) }, cluster = false) { true }
    }

    override suspend fun get(key: String): ByteArray? = send(null) { inner.get(key) }

    override suspend fun set(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
    ): Boolean = send(key) { inner.set(key, value, ttl, onlyIfAbsent) }

    override suspend fun setLoaded(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
        isCurrent: () -> Boolean,
    ): Boolean {
        val context = currentCoroutineContext().minusKey(Job)
        val reply =
            limiter.sendLoaded<Boolean>(key, isCurrent) {
                handOver<Boolean?>(context) { inner.set(key, value, ttl, onlyIfAbsent) }
            }
        return awaitGlide(reply, cluster = false) { true } == true
    }

    override suspend fun delete(key: String) = send(key) { inner.delete(key) }

    override fun follow(gate: OutageGate) {
        limiter.gate = gate
    }
}

/** A `System.Logger` that keeps what it receives, with the throwables as text, to check that nothing leaks. */
internal class CapturingLogger : System.Logger {
    private val lines = CopyOnWriteArrayList<String>()
    val messages: List<String> get() = lines.toList()

    /** Everything logged, joined, including the class and message of any throwable and its causes. */
    fun text(): String = lines.joinToString("\n")

    override fun getName(): String = "capturing"

    override fun isLoggable(level: System.Logger.Level): Boolean = true

    override fun log(
        level: System.Logger.Level,
        bundle: ResourceBundle?,
        msg: String?,
        thrown: Throwable?,
    ) {
        lines += "$level $msg" + generateSequence(thrown) { it.cause }.joinToString("") { " | ${it.javaClass.name}: ${it.message}" }
    }

    // The default of `log(Level, String)` calls the vararg overload with a null array, which Kotlin does not allow.
    override fun log(
        level: System.Logger.Level,
        msg: String?,
    ) {
        lines += "$level $msg"
    }

    override fun log(
        level: System.Logger.Level,
        bundle: ResourceBundle?,
        format: String?,
        vararg params: Any?,
    ) {
        lines += "$level $format ${params.joinToString()}"
    }
}

/**
 * The runtime of a test: virtual time, and the load dispatcher and the timer from `runTest`. The events of [listener] run
 * on the same scheduler, or on their own real thread with [realEvents].
 */
internal fun TestScope.testRuntime(
    checkpoints: Checkpoints = Checkpoints.NONE,
    logger: System.Logger = CapturingLogger(),
    listener: SmartCacheListener? = null,
    realEvents: Boolean = false,
    listenerWait: Duration = 1.seconds,
    closeWait: Duration = 5.seconds,
    eventDispatcher: CoroutineDispatcher? = null,
): CacheRuntime =
    StandardTestDispatcher(testScheduler).let { testDispatcher ->
        CacheRuntime(
            ticker = Ticker { testScheduler.currentTime * 1_000_000L },
            dispatcher = testDispatcher,
            executor = Executor { it.run() },
            checkpoints = checkpoints,
            timerDispatcher = testDispatcher,
            logger = logger,
            closeWait = closeWait,
            listener = listener,
            eventDispatcher = eventDispatcher ?: if (realEvents) null else testDispatcher,
            listenerWait = listenerWait,
        )
    }

/** A `remote` [SmartCaches] over [l2], with a [testRuntime] unless [runtime] is given. */
internal fun TestScope.remoteCaches(
    l2: L2Store,
    prefix: String = "app",
    checkpoints: Checkpoints = Checkpoints.NONE,
    logger: System.Logger = CapturingLogger(),
    codecFactory: (KType) -> ValueCodec<*> = { valueCodecFor<Any>(it) },
    startDown: String? = null,
    runtime: CacheRuntime = testRuntime(checkpoints, logger),
): SmartCaches =
    SmartCaches(
        runtime,
        l2,
        prefix,
        codecFactory,
        startDown = startDown,
    )
