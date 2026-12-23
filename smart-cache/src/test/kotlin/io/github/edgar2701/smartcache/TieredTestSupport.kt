// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.InvalidationBus
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.ValueCodec
import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KType

/**
 * Pub/sub in memory, for tests: every [InMemoryBus] of a channel receives what any of them publishes, the publisher
 * included (as in Valkey). Delivery is synchronous, on the thread that publishes, unless [hold] is on. It can lose,
 * hold back (to deliver later, in any order) and duplicate messages, and make `publish` fail.
 *
 * [log], when given, gets `PUBLISH channel` for every attempt, so that a test can see it in order with the L2 calls.
 */
internal class InMemoryBusHub(
    private val log: MutableList<String>? = null,
) {
    private val buses = CopyOnWriteArrayList<InMemoryBus>()

    /** Every payload published, as `channel` to payload, in order. Lost ones included. */
    val published = CopyOnWriteArrayList<Pair<String, String>>()
    private val toLose = AtomicInteger()

    /** When on, every message is delivered twice. */
    @Volatile var duplicate: Boolean = false

    /** When on, messages are kept in [held] instead of being delivered. */
    @Volatile var hold: Boolean = false
    val held = CopyOnWriteArrayList<Pair<String, String>>()

    /** When set, `publish` throws it after recording the attempt. */
    @Volatile var publishFailure: Throwable? = null

    /** Runs after each attempt to publish was recorded, before [publishFailure]. */
    @Volatile var onPublish: () -> Unit = {}

    /** When set, `subscribe` throws it after recording the attempt. */
    @Volatile var subscribeFailure: Throwable? = null

    /** Calls to `subscribe` of any bus of this hub. */
    val subscribeCalls = AtomicInteger()

    fun subscribe(channel: String) {
        log?.add("SUBSCRIBE $channel")
        subscribeCalls.incrementAndGet()
        subscribeFailure?.let { throw it }
    }

    fun bus(channel: String = "app:inv"): InMemoryBus = InMemoryBus(this, channel).also { buses += it }

    /** The next [count] published messages reach nobody. */
    fun loseNext(count: Int = 1) {
        toLose.addAndGet(count)
    }

    /** Delivers the held messages, in the order they were held, and stops holding. */
    fun releaseHeld() {
        hold = false
        val pending = held.toList()
        held.clear()
        pending.forEach { (channel, payload) -> inject(channel, payload) }
    }

    /** Delivers [payload] to every bus on [channel], as if someone else had published it. */
    fun inject(
        channel: String,
        payload: String,
    ) {
        buses.filter { it.channel == channel }.forEach { it.deliver(payload) }
    }

    fun publish(
        channel: String,
        payload: String,
    ) {
        log?.add("PUBLISH $channel")
        published += channel to payload
        onPublish()
        publishFailure?.let { throw it }
        if (toLose.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) return
        if (hold) {
            held += channel to payload
            return
        }
        inject(channel, payload)
        if (duplicate) inject(channel, payload)
    }

    fun remove(bus: InMemoryBus) {
        buses -= bus
    }
}

/** One subscriber and publisher of [hub] on [channel]. */
internal class InMemoryBus(
    private val hub: InMemoryBusHub,
    val channel: String,
) : InvalidationBus {
    @Volatile private var listener: ((String) -> Unit)? = null
    private val closeCounter = AtomicInteger()
    val closeCalls: Int get() = closeCounter.get()

    override fun listen(listener: (String) -> Unit) {
        this.listener = listener
    }

    override suspend fun publish(message: String) {
        hub.publish(channel, message)
    }

    override suspend fun subscribe() {
        hub.subscribe(channel)
    }

    fun deliver(payload: String) {
        listener?.invoke(payload)
    }

    override suspend fun close() {
        closeCounter.incrementAndGet()
        hub.remove(this)
    }
}

/** A `tiered` [SmartCaches] over [l2] and [bus]: virtual time, the load dispatcher and the timer from `runTest`. */
internal fun TestScope.tieredCaches(
    l2: L2Store,
    bus: InvalidationBus,
    prefix: String = "app",
    checkpoints: Checkpoints = Checkpoints.NONE,
    logger: System.Logger = CapturingLogger(),
    originId: String = UUID.randomUUID().toString(),
    codecFactory: (KType) -> ValueCodec<*> = { valueCodecFor<Any>(it) },
    startDown: String? = null,
): SmartCaches =
    StandardTestDispatcher(testScheduler).let { testDispatcher ->
        SmartCaches(
            CacheRuntime(
                ticker = Ticker { testScheduler.currentTime * 1_000_000L },
                dispatcher = testDispatcher,
                executor = Executor { it.run() },
                checkpoints = checkpoints,
                timerDispatcher = testDispatcher,
                logger = logger,
            ),
            l2,
            prefix,
            codecFactory,
            bus,
            originId,
            startDown,
        )
    }
