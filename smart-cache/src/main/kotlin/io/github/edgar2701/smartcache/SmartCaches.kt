// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.DefaultSmartCache
import io.github.edgar2701.smartcache.internal.DefaultSmartCachesAsync
import io.github.edgar2701.smartcache.internal.GlideConnection
import io.github.edgar2701.smartcache.internal.InvalidationBus
import io.github.edgar2701.smartcache.internal.InvalidationMessage
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.L2StoreException
import io.github.edgar2701.smartcache.internal.ManagedCache
import io.github.edgar2701.smartcache.internal.OutageMode
import io.github.edgar2701.smartcache.internal.RemoteSmartCache
import io.github.edgar2701.smartcache.internal.ResolvedOptions
import io.github.edgar2701.smartcache.internal.ValueCodec
import io.github.edgar2701.smartcache.internal.closedException
import io.github.edgar2701.smartcache.internal.keyFunctionFor
import io.github.edgar2701.smartcache.internal.setGlideLog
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
 * Each instance owns one daemon thread, `smart-cache-timer`, that enforces `loadTimeout` and times the events of a
 * listener, and, with a [SmartCacheListener], another one, `smart-cache-events`, that calls it. Only [close] stops them: an instance that is
 * never closed keeps them alive until the JVM exits.
 *
 * Log lines go to the [System.Logger] named `io.github.edgar2701.smartcache`. In `remote` and `tiered` some are written
 * on threads of GLIDE: its handler must not block, or it delays the requests to Valkey.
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

    /** `prefix:`, the start of every key in Valkey, for the caches and the outage mode. Unused in `local` mode. */
    private val keyPrefix = "$prefix:"

    /** The outage mode of §3.2, shared by every cache of this instance; only in `remote` and `tiered`. */
    private val outage: OutageMode? =
        l2?.let { store ->
            OutageMode(
                scope,
                store,
                bus,
                keyPrefix = keyPrefix,
                notice = { cache, encoded -> InvalidationMessage(originId, cache, encoded).encode() },
                caches = { synchronized(lock) { caches.values.toList() } },
                checkpoints = runtime.checkpoints,
                logger = runtime.logger,
                ticker = runtime.ticker,
                events = runtime.events,
            ).also(store::follow)
        }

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
    @JvmSynthetic
    internal fun <K : Any, V : Any> createCache(
        name: String,
        key: ((K) -> String)?,
        source: suspend (K) -> V?,
        options: CacheOptionsBuilder.() -> Unit,
        keyType: KType,
        valueType: KType,
    ): SmartCache<K, V> {
        if (closed.get()) throw closedException()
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
                RemoteSmartCache(
                    keyFunction,
                    source,
                    resolved,
                    runtime,
                    scope,
                    closed,
                    l2,
                    keyPrefix,
                    codec,
                    name,
                    checkNotNull(outage),
                    notify,
                )
            }
        synchronized(lock) {
            if (closed.get()) throw closedException()
            require(name !in caches) { "A cache named '$name' already exists" }
            caches[name] = cache
        }
        @Suppress("UNCHECKED_CAST")
        return cache as SmartCache<K, V>
    }

    init {
        // Last in the constructor: every field the listener uses is set. Before this, nothing of ours could be dropped.
        bus?.listen(::onNotice)
        startDown?.let { reason -> outage?.enter(reason, atStartup = true) }
    }

    /** Publishes the notice of [encoded] in the cache [name]. A failure is logged with its class name and swallowed (§3.1). */
    private suspend fun publish(
        bus: InvalidationBus,
        name: String,
        encoded: String,
    ) {
        try {
            val message = InvalidationMessage(originId, name, encoded).encode()
            checkNotNull(outage).deliverNotice(name, encoded) { bus.publish(message) }
        } catch (failure: Exception) {
            // Never the message of the failure: it could hold the key. Callers run this inside NonCancellable.
            val reason = (failure as? L2StoreException)?.reason ?: failure.javaClass.simpleName
            runtime.logger.log(System.Logger.Level.WARNING, "Publishing an invalidation notice failed: $reason")
        }
    }

    /**
     * §3's "notice received", on a thread of the Valkey client: ignores its own notices, malformed ones and those of a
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
    internal fun isInOutage(): Boolean = outage?.isDown ?: false

    /** Test probe: the number of pending keys of the outage mode. */
    internal fun pendingCount(): Int = outage?.pendingCount ?: 0

    /** Test probe: the timer thread of this instance. */
    internal fun timerThread(): Thread? = runtime.timerThread()

    /** Test probe: entries held in memory by the cache [name], after pending maintenance. */
    internal fun localEntryCount(name: String): Long = synchronized(lock) { caches[name] }?.entryCount() ?: 0L

    /** Test probe: loads in flight in the cache [name]. */
    internal fun loadsInFlight(name: String): Int = synchronized(lock) { caches[name] }?.loadsInFlight() ?: 0

    /** Test probe: keys with an open mark held in memory now in the cache [name]. */
    internal fun openMarks(name: String): Int = synchronized(lock) { caches[name] }?.openMarks() ?: 0

    /** Test probe: whether a thread waits for the lock of the mark of [encodedKey] in the cache [name]. */
    internal fun hasThreadWaitingForMark(
        name: String,
        encodedKey: String,
    ): Boolean = synchronized(lock) { caches[name] }?.hasThreadWaitingForMark(encodedKey) ?: false

    /** The Java view of this instance, with `CompletableFuture`. It shares this instance: closing either closes both. */
    public fun asAsync(): SmartCachesAsync = DefaultSmartCachesAsync(this)

    /**
     * Releases everything, cancels the loads in flight and stops the threads of this instance.
     * In `remote` and `tiered` it first waits, at most 5 s, for the changes under way (`put`, `invalidate`, the end of
     * `write`, and their notices) to reach Valkey; if Valkey may not have received them all, it logs a warning with the
     * number of keys. Writes of one key are sent one at a time, so for a heavily written key that wait may not be enough
     * even with a healthy server: the calls whose changes are not sent still end without error.
     * A change made after that, such as the end of a `write` whose block was still running, can still reach Valkey if the
     * connection is not closed yet. If it is not sent, or Valkey refuses it, that is logged: one line for all of them, and
     * only if this method did not already warn. A notice to the other instances that cannot be published after that is
     * logged once too, unless this method already warned or one of those changes was already logged.
     * With a [SmartCacheListener] it then waits, at most 1 s more, for the listener to take what is left, and discards
     * the rest: no call starts after the first `close()` returns, and one under way is not interrupted. It does not wait
     * when the listener is the one that calls it.
     * Without `close()` those daemon threads stay alive until the JVM exits. Calling it again has no effect.
     */
    override fun close() {
        val toClear =
            synchronized(lock) {
                if (!closed.compareAndSet(false, true)) return
                caches.values.toList()
            }
        scope.cancel()
        // What is being sent to Valkey goes first: deletes, puts and their notices.
        outage?.close(runtime.closeWait)
        runtime.events?.close(runtime.listenerWait)
        toClear.forEach { it.clear() }
        runtime.stopThreads()
        closeConnections(l2, bus, runtime.logger)
    }

    public companion object {
        /**
         * Sets the level of the log of the Valkey client, which goes to standard output. Call it also to go back there
         * after the overload with a file.
         *
         * This is the native log of the client, not the log of this library, which goes to [System.Logger]. It applies to
         * the whole JVM, and the library never changes it by itself. It can be called at any moment, but call it before
         * the first [remote] or [tiered] so that it covers their lines too. It loads the native library of the client.
         *
         * The levels are `OFF`, `ERROR`, `WARNING` and `INFO`. There is no more detail because it is not verified that
         * the password stays out of it. The lines can show addresses of the servers.
         *
         * @throws IllegalArgumentException for any other level.
         */
        @JvmStatic
        public fun setValkeyClientLog(level: System.Logger.Level): Unit = setGlideLog(level, fileName = null)

        /**
         * Like the one-argument [setValkeyClientLog], but the log goes to files instead of standard output.
         *
         * The files are `glide-logs/<fileName>.<date and hour>`, under the working directory. The environment variable
         * `GLIDE_LOG_DIR` sets another directory, and an absolute [fileName] is used as it is.
         *
         * The directory must stay writable: if the client cannot create a file, it can end the whole process. Use a
         * directory where only your application can write. This call creates the directory and checks once that a file
         * can be created in it. With `OFF` the file is not used, and this call neither creates nor checks anything, but
         * the client itself creates the directory of `GLIDE_LOG_DIR` if it does not exist.
         *
         * @throws IllegalArgumentException for any other level; if [fileName] is blank, ends in a separator or is not a
         *   valid path; or if a file cannot be created there.
         */
        @JvmStatic
        public fun setValkeyClientLog(
            level: System.Logger.Level,
            fileName: String,
        ): Unit = setGlideLog(level, fileName)

        /** A [SmartCaches] that keeps its entries in the memory of this process. */
        @JvmStatic
        public fun local(): SmartCaches = SmartCaches(CacheRuntime())

        /**
         * A [SmartCaches] that keeps its entries in Valkey and nowhere else, shared by every instance that uses the same
         * [prefix]. It connects now and returns once Valkey answered, or once it found that Valkey does not answer.
         *
         * Values are stored in Valkey under `prefix:cache:key` (no braces). Every value is stored as protobuf, with no codec
         * to write; `String` and `ByteArray` are stored as they are. A value type that cannot be stored is rejected when
         * the cache is created.
         *
         * **`ByteArray` values are not copied.** Do not modify an array after you pass it to `put`, or after you get it
         * from `get`: the library hands the same array to the Valkey client and returns the same array it got from it.
         *
         * **When Valkey does not answer** (at startup, or when an order times out or loses its connection), the
         * instance enters outage mode and logs one warning: no operation waits for Valkey, which is probed every 5 s.
         * Meanwhile `get` goes to the source of truth (one load per key) and keeps nothing, unless the cache sets
         * `outageTtl`: then what it loads or `put`s stays in memory for `outageTtl`. `put`, `invalidate` and `write`
         * end without error, and the keys they changed are deleted from Valkey when it answers again. A deletion that
         * Valkey refuses then is tried again as below. A wrong host, port, TLS setting or certificate looks the same and
         * starts the instance in outage mode; on a cluster, a wrong TLS setting or certificate throws instead, because a
         * node answers. With a `requestTimeout` of more than about 5 s, a wrong TLS setting or certificate may throw
         * instead. A client key that does not match its certificate throws, also on a single server.
         *
         * **When Valkey refuses an order** (permissions or data), only that operation fails: a load uses the source,
         * and `put` and `invalidate` throw [SmartCacheException] after trying. A `write` whose block completed returns its
         * result: only the [SmartCacheListener] and the log tell of the refusal. The library tries to delete that key
         * again in the background until Valkey accepts it or `ttl` passes, and meanwhile this instance does not read it
         * from Valkey: it asks the source and, with `outageTtl`, keeps what it loads in memory for that time. The keys
         * are retried one at a time, in rounds that start 5 s after the previous one ends. At most 100 000 changed keys
         * are tracked, those of an outage included: beyond that, a key is not retried and this instance can read its old
         * value from Valkey until `ttl`. The user needs `PING`, `INFO` (the client uses it to connect) and `GET`, `SET`
         * and `DEL` on the keys `prefix:*`; on a cluster also `CLUSTER SLOTS`, granted on every node.
         *
         * Each instance owns a Valkey client and one daemon thread, `smart-cache-timer` (and `smart-cache-events` with a
         * listener); [close] releases them. Neither the messages nor the logs hold keys, values or passwords.
         *
         * @param config how to reach Valkey. Its password never leaves it.
         * @param prefix `[A-Za-z0-9_.-]{1,64}` (ASCII only): the namespace of the keys of this application.
         * @throws IllegalArgumentException if [prefix] does not match the pattern.
         * @throws SmartCacheException if Valkey refuses the password or the user (wrong password, none when it needs one,
         * or a user without `PING` or `INFO`), or, on a cluster, if a node answers but the client cannot connect.
         */
        @JvmStatic
        public fun remote(
            config: ValkeyConfig,
            prefix: String,
        ): SmartCaches = connectRemote(config, prefix, CacheRuntime())

        /**
         * As the [remote] of two arguments, and [listener] learns of what happens to the instance, on its thread
         * `smart-cache-events`. See [SmartCacheListener].
         */
        @JvmStatic
        public fun remote(
            config: ValkeyConfig,
            prefix: String,
            listener: SmartCacheListener,
        ): SmartCaches = connectRemote(config, prefix, CacheRuntime(listener = listener))

        /** [remote] with its [runtime]: tests pass one with their own logger. */
        internal fun connectRemote(
            config: ValkeyConfig,
            prefix: String,
            runtime: CacheRuntime,
        ): SmartCaches {
            require(NAME_PATTERN.matches(prefix)) { "A prefix must match [A-Za-z0-9_.-]{1,64}" }
            val opened = open(config, channel = null, runtime)
            return buildOrClose(opened.store, null, runtime) {
                SmartCaches(runtime, opened.store, prefix, startDown = opened.down?.reason)
            }
        }

        /**
         * A [SmartCaches] that keeps its entries in memory (L1) and in Valkey (L2), shared by every instance that uses the
         * same [prefix]. A `get` reads memory first, then Valkey, then the source of truth. After `put`, `invalidate` or
         * `write` changes Valkey, the other instances are told through the pub/sub channel `prefix:inv` and drop their copy
         * from memory. It connects now and returns once it is subscribed to that channel, or once it found that Valkey
         * does not answer.
         *
         * A notice can be lost (for example, while the client reconnects): then another instance can keep serving the old
         * value from memory for `localTtl` at most. Memory keeps an entry for `localTtl` (by default the smaller of `ttl`
         * and one minute); Valkey keeps it for `ttl`. `put` does not write to memory: the next `get` reads Valkey.
         *
         * Values are stored as in [remote]: under `prefix:cache:key`, as protobuf, `String` and `ByteArray` as they are.
         * **`ByteArray` values are not copied**, in memory or in Valkey: do not modify an array after `put` or `get`.
         *
         * **When Valkey does not answer**, as in [remote], the instance enters outage mode and works as a plain memory
         * cache: `get` keeps what it loads for `outageTtl` (by default `localTtl`), `put` keeps its value for
         * `outageTtl`, and what was already in memory keeps its `localTtl`. No notices are sent meanwhile, so another
         * instance can serve an old value until it expires in its memory. When Valkey answers again the instance
         * subscribes if it was not yet subscribed, deletes from Valkey the keys changed meanwhile, publishes their
         * notices, empties its memory and goes back to normal. A deletion that Valkey refuses then is tried again as in
         * [remote], with the same limit; meanwhile this instance asks the source for that key and keeps what it loads
         * for `outageTtl`. A user without `SUBSCRIBE` or without access to the channel keeps the instance in outage
         * mode, with the warning in the log.
         *
         * **When Valkey refuses an order**, as in [remote]; the notice of a refused `put`, `invalidate` or `write` is
         * published all the same. A notice that Valkey refuses is logged and the operation succeeds; one that gets no
         * answer starts the outage mode, and its key is deleted and published again on recovery. The user needs, besides what
         * [remote] needs, `PUBLISH`, `SUBSCRIBE` and `UNSUBSCRIBE` on the channel `prefix:inv`. `UNSUBSCRIBE` is used
         * only on close: without it all works, but GLIDE writes one `ERROR` line per close.
         *
         * Each instance owns one Valkey client, which also receives the notices, and one daemon thread,
         * `smart-cache-timer` (and `smart-cache-events` with a listener); [close] releases them. Neither the messages nor
         * the logs hold keys, values or passwords.
         *
         * @param config how to reach Valkey. Its password never leaves it.
         * @param prefix `[A-Za-z0-9_.-]{1,64}` (ASCII only): the namespace of the keys and of the channel of this
         * application.
         * @throws IllegalArgumentException if [prefix] does not match the pattern.
         * @throws SmartCacheException as [remote].
         */
        @JvmStatic
        public fun tiered(
            config: ValkeyConfig,
            prefix: String,
        ): SmartCaches = connectTiered(config, prefix, CacheRuntime())

        /**
         * As the [tiered] of two arguments, and [listener] learns of what happens to the instance, on its thread
         * `smart-cache-events`. See [SmartCacheListener].
         */
        @JvmStatic
        public fun tiered(
            config: ValkeyConfig,
            prefix: String,
            listener: SmartCacheListener,
        ): SmartCaches = connectTiered(config, prefix, CacheRuntime(listener = listener))

        /** [tiered] with its [runtime]: tests pass one with their own logger. */
        internal fun connectTiered(
            config: ValkeyConfig,
            prefix: String,
            runtime: CacheRuntime,
        ): SmartCaches {
            require(NAME_PATTERN.matches(prefix)) { "A prefix must match [A-Za-z0-9_.-]{1,64}" }
            val opened = open(config, channel = "$prefix:inv", runtime)
            return buildOrClose(opened.store, opened.bus, runtime) {
                SmartCaches(runtime, opened.store, prefix, bus = opened.bus, startDown = opened.down?.reason)
            }
        }

        /** Opens the Valkey client of an instance; a refusal becomes a [SmartCacheException] with a class name only. */
        private fun open(
            config: ValkeyConfig,
            channel: String?,
            runtime: CacheRuntime,
        ): GlideConnection.Opened =
            try {
                GlideConnection.open(config, channel, runtime.logger)
            } catch (failure: L2StoreException) {
                runtime.stopThreads()
                // Only the class name of GLIDE's error: its message could hold the password.
                throw SmartCacheException("Could not connect to Valkey: ${failure.reason}")
            }

        /**
         * Runs [build] over a [store] (and [bus]) that already connected. If it throws, they are closed before the error
         * goes on: nobody else holds them, and an open client would leak.
         */
        internal fun buildOrClose(
            store: L2Store,
            bus: InvalidationBus?,
            runtime: CacheRuntime? = null,
            build: () -> SmartCaches,
        ): SmartCaches =
            try {
                build()
            } catch (failure: Throwable) {
                closeConnections(store, bus, runtime?.logger ?: System.getLogger(CacheRuntime.LOGGER_NAME))
                runtime?.stopThreads()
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
