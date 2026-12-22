// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.DefaultSmartCache
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.ResolvedOptions
import io.github.edgar2701.smartcache.internal.ValueCodec
import io.github.edgar2701.smartcache.internal.keyFunctionFor
import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * Factory and owner of the caches of one application. Create it with [local] and close it with [close].
 *
 * Each instance owns one daemon thread, `smart-cache-timer`, that enforces `loadTimeout`. Only [close] stops it: an
 * instance that is never closed keeps that thread alive until the JVM exits.
 */
public class SmartCaches internal constructor(
    private val runtime: CacheRuntime,
    private val l2: L2Store? = null,
    private val prefix: String = "",
    private val codecFactory: (KType) -> ValueCodec<*> = { valueCodecFor<Any>(it) },
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    private val caches = HashMap<String, DefaultSmartCache<*, *>>()

    // The loads run here, not in the scope of whoever calls `get`; `close()` cancels it.
    private val scope = CoroutineScope(SupervisorJob() + runtime.dispatcher + CoroutineName("smart-cache"))

    /**
     * Creates the cache [name].
     *
     * @param name `[A-Za-z0-9_.-]{1,64}`, unique in this [SmartCaches].
     * @param key converts a key to text. Required unless `K` is `String`, `Int`, `Long` or `java.util.UUID`
     * (those use `toString()`). Two different keys must give different texts, and the text cannot be empty.
     * @param source read-only source of truth; a `null` result is returned and not cached.
     * @param options see [CacheOptionsBuilder].
     */
    public inline fun <reified K : Any, reified V : Any> cache(
        name: String,
        noinline key: ((K) -> String)? = null,
        noinline source: suspend (K) -> V?,
        noinline options: CacheOptionsBuilder.() -> Unit,
    ): SmartCache<K, V> = createCache(name, key, source, options, typeOf<K>(), typeOf<V>())

    // `valueType` is for the modes that encode values (tasks 3 and 4); `local` accepts any class.
    @Suppress("UNUSED_PARAMETER")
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
        if (l2 != null) TODO("task 4: remote caches")
        val resolved = ResolvedOptions.forLocal(CacheOptionsBuilder().apply(options))
        val keyFunction = keyFunctionFor(keyType, key)
        val cache = DefaultSmartCache(keyFunction, source, resolved, runtime, scope, closed)
        synchronized(lock) {
            check(!closed.get()) { "SmartCaches is closed" }
            require(name !in caches) { "A cache named '$name' already exists" }
            caches[name] = cache
        }
        return cache
    }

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
    }

    public companion object {
        /** A [SmartCaches] that keeps its entries in the memory of this process. */
        @JvmStatic
        public fun local(): SmartCaches = SmartCaches(CacheRuntime())

        /** Skeleton, task 4. */
        @JvmStatic
        public fun remote(
            config: ValkeyConfig,
            prefix: String,
        ): SmartCaches = TODO("task 4")

        private val NAME_PATTERN = Regex("[A-Za-z0-9_.-]{1,64}")
    }
}
