// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.DefaultSmartCache
import io.github.edgar2701.smartcache.internal.GlideInvalidationBus
import io.github.edgar2701.smartcache.internal.GlideL2Store
import io.github.edgar2701.smartcache.internal.InvalidationBus
import io.github.edgar2701.smartcache.internal.InvalidationMessage
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.L2StoreException
import io.github.edgar2701.smartcache.internal.ManagedCache
import io.github.edgar2701.smartcache.internal.RemoteSmartCache
import io.github.edgar2701.smartcache.internal.ResolvedOptions
import io.github.edgar2701.smartcache.internal.ValueCodec
import io.github.edgar2701.smartcache.internal.keyFunctionFor
import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * Factory and owner of the caches of one application. Create it with [local], [remote] or [tiered] and close it with
 * [close].
 *
 * Each instance owns one daemon thread, `smart-cache-timer`, that enforces `loadTimeout`. Only [close] stops it: an
 * instance that is never closed keeps that thread alive until the JVM exits.
 */
public class SmartCaches internal constructor(
    private val runtime: CacheRuntime,
    private val l2: L2Store? = null,
    private val prefix: String = "",
    private val codecFactory: (KType) -> ValueCodec<*> = { valueCodecFor<Any>(it) },
    /** Only in `tiered`; then [l2] is set too. */
    private val bus: InvalidationBus? = null,
    /** Identifies the notices of this instance on the channel, so that it ignores its own (§3). */
    internal val originId: String = UUID.randomUUID().toString(),
    /** When set, Valkey did not answer at startup for this reason (a class name): the instance starts in outage mode. */
    startDown: String? = null,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    private val caches = HashMap<String, ManagedCache>()

    // The loads run here, not in the scope of whoever calls `get`; `close()` cancels it.
    private val scope = CoroutineScope(SupervisorJob() + runtime.dispatcher + CoroutineName("smart-cache"))

    /**
     * Creates the cache [name].
     *
     * @param name `[A-Za-z0-9_.-]{1,64}` (ASCII only), unique in this [SmartCaches].
     * @param key converts a key to text. Required unless `K` is `String`, `Int`, `Long` or `java.util.UUID`
     * (those use `toString()`). Two different keys must give different texts, and the text can be neither empty nor
     * hold a lone UTF-16 surrogate: each operation rejects such a key with [IllegalArgumentException].
     * @param source read-only source of truth; a `null` result is returned and not cached.
     * @param options see [CacheOptionsBuilder].
     */
    public inline fun <reified K : Any, reified V : Any> cache(
        name: String,
        noinline key: ((K) -> String)? = null,
        noinline source: suspend (K) -> V?,
        noinline options: CacheOptionsBuilder.() -> Unit,
    ): SmartCache<K, V> = createCache(name, key, source, options, typeOf<K>(), typeOf<V>())

    @PublishedApi
    internal fun <K : Any, V : Any> createCache(
        name: String,
        key: ((K) -> String)?,
        source: suspend (K) -> V?,
        options: CacheOptionsBuilder.() -> Unit,
        keyType: KType,
        valueType: KType,
    ): SmartCache<K, V> {
        check(!closed.get()) { "SmartCaches is closed" }
        require(NAME_PATTERN.matches(name)) { "A cache name must match [A-Za-z0-9_.-]{1,64}" }
        val builder = CacheOptionsBuilder().apply(options)
        val cache: ManagedCache =
            if (l2 == null) {
                val resolved = ResolvedOptions.forLocal(builder)
                DefaultSmartCache(keyFunctionFor(keyType, key), source, resolved, runtime, scope, closed)
            } else {
                val resolved = if (bus == null) ResolvedOptions.forRemote(builder) else ResolvedOptions.forTiered(builder)
                val keyFunction = keyFunctionFor(keyType, key)

                // Built once, now: a type that cannot be stored is rejected at creation, not at the first `get`.
                @Suppress("UNCHECKED_CAST")
                val codec = codecFactory(valueType) as ValueCodec<V>
                val notify: suspend (String) -> Unit = if (bus == null) NO_NOTICE else { encoded -> publish(bus, name, encoded) }
                RemoteSmartCache(keyFunction, source, resolved, runtime, scope, closed, l2, "$prefix:$name:", codec, notify)
            }
        synchronized(lock) {
            check(!closed.get()) { "SmartCaches is closed" }
            require(name !in caches) { "A cache named '$name' already exists" }
            caches[name] = cache
        }
        @Suppress("UNCHECKED_CAST")
        return cache as SmartCache<K, V>
    }

    init {
        // Last in the constructor: every field the listener uses is set. Before this, nothing of ours could be dropped.
        bus?.listen(::onNotice)
    }

    /** Publishes the notice of [encoded] in the cache [name]. A failure is logged with its class name and swallowed (§3.1). */
    private suspend fun publish(
        bus: InvalidationBus,
        name: String,
        encoded: String,
    ) {
        try {
            bus.publish(InvalidationMessage(originId, name, encoded).encode())
        } catch (failure: Exception) {
            // Never the message of the failure: it could hold the key. Callers run this inside NonCancellable.
            val reason = (failure as? L2StoreException)?.reason ?: failure.javaClass.simpleName
            runtime.logger.log(System.Logger.Level.WARNING, "Publishing an invalidation notice failed: $reason")
        }
    }

    /**
     * §3's "aviso recibido", on a thread of the Valkey client: ignores its own notices, malformed ones and those of a
     * cache it does not have; otherwise drops the key in that cache. It never throws and never logs the message.
     */
    private fun onNotice(payload: String) {
        if (closed.get()) return
        val message = InvalidationMessage.parse(payload) ?: return
        if (message.originId == originId) return
        val cache = synchronized(lock) { caches[message.cache] } ?: return
        cache.onNotice(message.key)
    }

    /** Test probe: whether the instance is in outage mode (§3.2). */
    internal fun isInOutage(): Boolean = false

    /** Test probe: the number of pending keys of the outage mode. */
    internal fun pendingCount(): Int = 0

    /** Test probe: the timer thread of this instance. */
    internal fun timerThread(): Thread? = runtime.timerThread()

    /** Test probe: entries held in memory by the cache [name], after pending maintenance. */
    internal fun localEntryCount(name: String): Long = synchronized(lock) { caches[name] }?.entryCount() ?: 0L

    /** Test probe: loads in flight in the cache [name]. */
    internal fun loadsInFlight(name: String): Int = synchronized(lock) { caches[name] }?.loadsInFlight() ?: 0

    /** Test probe: whether a thread waits for the lock of the mark of [encodedKey] in the cache [name]. */
    internal fun hasThreadWaitingForMark(
        name: String,
        encodedKey: String,
    ): Boolean = synchronized(lock) { caches[name] }?.hasThreadWaitingForMark(encodedKey) ?: false

    /**
     * Releases everything, cancels the loads in flight and stops the `smart-cache-timer` thread of this instance.
     * Without it that daemon thread stays alive until the JVM exits. Calling it again has no effect.
     */
    override fun close() {
        val toClear =
            synchronized(lock) {
                if (!closed.compareAndSet(false, true)) return
                caches.values.toList()
            }
        scope.cancel()
        toClear.forEach { it.clear() }
        runtime.shutdownTimer()
        closeConnections(l2, bus, runtime.logger)
    }

    public companion object {
        /** A [SmartCaches] that keeps its entries in the memory of this process. */
        @JvmStatic
        public fun local(): SmartCaches = SmartCaches(CacheRuntime())

        /**
         * A [SmartCaches] that keeps its entries in Valkey and nowhere else, shared by every instance that uses the same
         * [prefix]. It connects now and blocks until it is connected.
         *
         * Values are stored in Valkey under `prefix:cache:key` (no braces). Every value is stored as protobuf, with no codec
         * to write; `String` and `ByteArray` are stored as they are. A value type that cannot be stored is rejected when
         * the cache is created.
         *
         * **`ByteArray` values are not copied.** Do not modify an array after you pass it to `put`, or after you get it
         * from `get`: the library hands the same array to the Valkey client and returns the same array it got from it.
         *
         * Each instance owns a Valkey client and one daemon thread, `smart-cache-timer`; [close] releases both.
         *
         * Provisional behavior until the outage mode arrives: if Valkey fails when a value is read or stored by a load, the
         * source of truth is used and its value returned; if it fails in `put`, `invalidate` or `write`'s invalidation,
         * [SmartCacheException] is thrown after trying. Neither the messages nor the logs hold keys, values or passwords.
         *
         * @param config how to reach Valkey. Its password never leaves it.
         * @param prefix `[A-Za-z0-9_.-]{1,64}` (ASCII only): the namespace of the keys of this application.
         * @throws IllegalArgumentException if [prefix] does not match the pattern.
         * @throws SmartCacheException if Valkey cannot be reached or refuses the credentials.
         */
        @JvmStatic
        public fun remote(
            config: ValkeyConfig,
            prefix: String,
        ): SmartCaches = connectRemote(config, prefix, CacheRuntime())

        /** [remote] with its [runtime]: tests pass one with their own logger. */
        internal fun connectRemote(
            config: ValkeyConfig,
            prefix: String,
            runtime: CacheRuntime,
        ): SmartCaches {
            require(NAME_PATTERN.matches(prefix)) { "A prefix must match [A-Za-z0-9_.-]{1,64}" }
            val store =
                try {
                    GlideL2Store.connect(config)
                } catch (failure: L2StoreException) {
                    // Only the class name of GLIDE's error: its message could hold the password.
                    throw SmartCacheException("Could not connect to Valkey: ${failure.reason}")
                }
            return buildOrClose(store, null) { SmartCaches(runtime, store, prefix) }
        }

        /**
         * A [SmartCaches] that keeps its entries in memory (L1) and in Valkey (L2), shared by every instance that uses the
         * same [prefix]. A `get` reads memory first, then Valkey, then the source of truth. After `put`, `invalidate` or
         * `write` changes Valkey, the other instances are told through the pub/sub channel `prefix:inv` and drop their copy
         * from memory. It connects now and blocks until it is connected and subscribed to that channel.
         *
         * A notice can be lost (for example, while the client reconnects): then another instance can keep serving the old
         * value from memory for `localTtl` at most. Memory keeps an entry for `localTtl` (by default the smaller of `ttl`
         * and one minute); Valkey keeps it for `ttl`. `put` does not write to memory: the next `get` reads Valkey.
         *
         * Values are stored as in [remote]: under `prefix:cache:key`, as protobuf, `String` and `ByteArray` as they are.
         * **`ByteArray` values are not copied**, in memory or in Valkey: do not modify an array after `put` or `get`.
         *
         * Each instance owns one Valkey client, which also receives the notices, and one daemon thread,
         * `smart-cache-timer`; [close] releases both.
         *
         * Provisional behavior until the outage mode arrives, as in [remote]: if Valkey fails when a value is read or
         * stored by a load, the source of truth is used and its value returned (and kept in memory only if Valkey has
         * it); if it fails in `put`, `invalidate` or `write`'s invalidation, the notice is still published and
         * [SmartCacheException] is thrown after trying. A notice that cannot be published is logged and the operation
         * succeeds. Neither the messages nor the logs hold keys, values or passwords.
         *
         * @param config how to reach Valkey. Its password never leaves it.
         * @param prefix `[A-Za-z0-9_.-]{1,64}` (ASCII only): the namespace of the keys and of the channel of this
         * application.
         * @throws IllegalArgumentException if [prefix] does not match the pattern.
         * @throws SmartCacheException if Valkey cannot be reached, refuses the credentials or the subscription fails.
         */
        @JvmStatic
        public fun tiered(
            config: ValkeyConfig,
            prefix: String,
        ): SmartCaches = connectTiered(config, prefix, CacheRuntime())

        /** [tiered] with its [runtime]: tests pass one with their own logger. */
        internal fun connectTiered(
            config: ValkeyConfig,
            prefix: String,
            runtime: CacheRuntime,
        ): SmartCaches {
            require(NAME_PATTERN.matches(prefix)) { "A prefix must match [A-Za-z0-9_.-]{1,64}" }
            val connection =
                try {
                    GlideInvalidationBus.connect(config, "$prefix:inv")
                } catch (failure: L2StoreException) {
                    // Only the class name of GLIDE's error: its message could hold the password.
                    throw SmartCacheException("Could not connect to Valkey: ${failure.reason}")
                }
            return buildOrClose(connection.store, connection.bus) {
                SmartCaches(runtime, connection.store, prefix, bus = connection.bus)
            }
        }

        /**
         * Runs [build] over a [store] (and [bus]) that already connected. If it throws, they are closed before the error
         * goes on: nobody else holds them, and an open client would leak.
         */
        internal fun buildOrClose(
            store: L2Store,
            bus: InvalidationBus?,
            build: () -> SmartCaches,
        ): SmartCaches =
            try {
                build()
            } catch (failure: Throwable) {
                closeConnections(store, bus, System.getLogger(CacheRuntime.LOGGER_NAME))
                throw failure
            }

        /** Closes [bus] and then [l2]. Never throws; a failure is logged with its class name and nothing else. */
        private fun closeConnections(
            l2: L2Store?,
            bus: InvalidationBus?,
            logger: System.Logger,
        ) {
            if (l2 == null && bus == null) return
            try {
                runBlocking {
                    try {
                        bus?.close()
                    } finally {
                        l2?.close()
                    }
                }
            } catch (failure: Exception) {
                logger.log(System.Logger.Level.WARNING, "Closing the Valkey client failed: ${failure.javaClass.simpleName}")
            }
        }

        private val NO_NOTICE: suspend (String) -> Unit = {}

        private val NAME_PATTERN = Regex("[A-Za-z0-9_.-]{1,64}")
    }
}
