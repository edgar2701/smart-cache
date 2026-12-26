// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.CacheOptionsBuilder
import io.github.edgar2701.smartcache.LoadTimeoutException
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCacheException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.reflect.KType
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * The options of one cache after validation. [localTtl] is set only in `tiered`, the one mode with L1 and L2. [outageTtl]
 * is the lifetime in memory of what is stored while Valkey is down (§3.2): always set in `tiered`, optional in `remote`.
 */
internal class ResolvedOptions(
    val ttl: Duration,
    val maxEntries: Long,
    val loadTimeout: Duration,
    val outageTtl: Duration? = null,
    val localTtl: Duration? = null,
) {
    companion object {
        /** Validates [builder] for `local` mode. Messages never contain keys or values. */
        fun forLocal(builder: CacheOptionsBuilder): ResolvedOptions {
            val ttl = commonOptions(builder)
            require(builder.localTtl == null) { "localTtl is not supported in local mode" }
            require(builder.outageTtl == null) { "outageTtl is not supported in local mode" }
            return ResolvedOptions(ttl, builder.maxEntries, builder.loadTimeout)
        }

        /** Validates [builder] for `remote` mode: no `localTtl`, and an `outageTtl` above zero and not above `ttl`. */
        fun forRemote(builder: CacheOptionsBuilder): ResolvedOptions {
            val ttl = commonOptions(builder)
            require(builder.localTtl == null) { "localTtl is only supported in tiered mode" }
            val outageTtl = builder.outageTtl
            if (outageTtl != null) {
                require(outageTtl > Duration.ZERO) { "outageTtl must be greater than zero" }
                require(outageTtl <= ttl) { "outageTtl must not be greater than ttl" }
            }
            return ResolvedOptions(ttl, builder.maxEntries, builder.loadTimeout, outageTtl)
        }

        /**
         * Validates [builder] for `tiered` mode. `localTtl` defaults to the smaller of `ttl` and one minute, `outageTtl` to
         * `localTtl`; both must be above zero and not above `ttl`.
         */
        fun forTiered(builder: CacheOptionsBuilder): ResolvedOptions {
            val ttl = commonOptions(builder)
            val localTtl = builder.localTtl ?: minOf(ttl, DEFAULT_LOCAL_TTL)
            require(localTtl > Duration.ZERO) { "localTtl must be greater than zero" }
            require(localTtl <= ttl) { "localTtl must not be greater than ttl" }
            val outageTtl = builder.outageTtl ?: localTtl
            require(outageTtl > Duration.ZERO) { "outageTtl must be greater than zero" }
            require(outageTtl <= ttl) { "outageTtl must not be greater than ttl" }
            return ResolvedOptions(ttl, builder.maxEntries, builder.loadTimeout, outageTtl, localTtl)
        }

        private val DEFAULT_LOCAL_TTL = 1.minutes

        /** The rules of every mode; returns `ttl`. */
        private fun commonOptions(builder: CacheOptionsBuilder): Duration {
            val ttl = requireNotNull(builder.ttl) { "ttl is required" }
            require(ttl > Duration.ZERO) { "ttl must be greater than zero" }
            require(ttl.isFinite()) { "ttl must be finite" }
            require(builder.maxEntries > 0) { "maxEntries must be greater than zero" }
            require(builder.loadTimeout > Duration.ZERO) { "loadTimeout must be greater than zero" }
            return ttl
        }
    }
}

/**
 * Checks the text of a key before anything else runs: not empty, and no lone UTF-16 surrogate (a high one not followed
 * by a low one, or a low one not preceded by a high one). In UTF-8 a lone surrogate becomes `?`, so two different keys
 * would share one entry in Valkey. The messages are fixed text: they never hold the key.
 */
internal fun requireValidKeyText(encoded: String) {
    require(encoded.isNotEmpty()) { "A key cannot be converted to an empty text" }
    var i = 0
    while (i < encoded.length) {
        val c = encoded[i]
        if (Character.isHighSurrogate(c) && i + 1 < encoded.length && Character.isLowSurrogate(encoded[i + 1])) {
            i += 2
            continue
        }
        require(!Character.isSurrogate(c)) { "A key cannot contain an unpaired UTF-16 surrogate" }
        i++
    }
}

/** Resolves how a key becomes text (decision H). Throws [IllegalArgumentException] for a type without a default. */
internal fun <K : Any> keyFunctionFor(
    keyType: KType,
    key: ((K) -> String)?,
): (K) -> String {
    if (key != null) return key
    return when (keyType.classifier) {
        String::class, Int::class, Long::class, UUID::class -> { k -> k.toString() }

        else -> throw IllegalArgumentException(
            "Keys of type $keyType need a `key` function that turns them into a unique, non-empty String. " +
                "Only String, Int, Long and UUID are converted automatically",
        )
    }
}

/**
 * The cache of `local` mode: L1 only, with one load per key (§3's `get`, without the L2 steps). [RemoteSmartCache]
 * has L2, invalidation messages and outage mode around the same steps.
 */
internal class DefaultSmartCache<K : Any, V : Any>(
    private val keyFunction: (K) -> String,
    private val source: suspend (K) -> V?,
    private val options: ResolvedOptions,
    private val runtime: CacheRuntime,
    scope: CoroutineScope,
    private val closed: AtomicBoolean,
) : SmartCache<K, V>,
    ManagedCache {
    private val marks = Marks()
    private val local = LocalCache(options.maxEntries, runtime.ticker, runtime.executor)
    private val flights =
        SingleFlight(
            scope,
            loadTimeout = options.loadTimeout,
            timerDispatcher = runtime.timerDispatcher,
            // The late load must store nothing: changing the mark is enough, `storeInLocal` checks it under the lock.
            onTimeout = { encoded -> marks.withStripe(encoded) { marks.bump(encoded) } },
            timeoutError = { LoadTimeoutException("The load did not finish within loadTimeout") },
            closedError = ::closedException,
            sourceCancelledError = { cancellation ->
                SmartCacheException("The source of truth threw a CancellationException while the load was active", cancellation)
            },
            afterJoin = runtime.checkpoints.afterJoin,
        )
    private val checkpoints = runtime.checkpoints

    override suspend fun get(key: K): V? {
        val encoded = encode(key)
        @Suppress("UNCHECKED_CAST")
        (local.getIfPresent(encoded) as V?)?.let { return it }
        @Suppress("UNCHECKED_CAST")
        return flights.join(encoded) { deadline -> load(encoded, key, deadline) } as V?
    }

    override suspend fun <R> write(
        key: K,
        vararg otherKeys: K,
        block: suspend () -> R,
    ): R {
        val encoded = ArrayList<String>(1 + otherKeys.size)
        encoded += encode(key)
        otherKeys.mapTo(encoded) { encode(it) }
        val result =
            try {
                block()
            } catch (failure: Throwable) {
                // The write may have been applied even if it failed or was cancelled: invalidate anyway.
                invalidateAll(encoded)?.let { if (it !== failure) failure.addSuppressed(it) }
                throw failure
            }
        invalidateAll(encoded)?.let { throw it }
        return result
    }

    override suspend fun invalidate(key: K) {
        val encoded = encode(key)
        checkpoints.beforeInvalidate(encoded)
        drop(encoded)
    }

    override suspend fun put(
        key: K,
        value: V,
    ) {
        val encoded = encode(key)
        marks.withStripe(encoded) {
            // `drop` and the store are one step: a load that finishes now sees the changed mark and stores nothing.
            marks.bump(encoded)
            flights.forget(encoded)
            local.put(encoded, value, options.ttl)
        }
    }

    /** Empties L1 when the [io.github.edgar2701.smartcache.SmartCaches] closes. */
    override fun clear() {
        local.invalidateAll()
    }

    /** Loads in flight. Used by tests. */
    override fun loadsInFlight(): Int = flights.size

    override fun openMarks(): Int = marks.openCount

    /** Whether a thread waits for the lock of [encoded]'s mark. Used by tests. */
    override fun hasThreadWaitingForMark(encoded: String): Boolean = marks.lockOf(encoded).hasQueuedThreads()

    /** Entries held in memory. Used by tests. */
    override fun entryCount(): Long = local.entryCount()

    /** §3's `drop`: increments the mark, detaches the load in flight and removes the entry, in that order. */
    private fun drop(encoded: String) {
        marks.withStripe(encoded) {
            marks.bump(encoded)
            flights.forget(encoded)
            local.invalidate(encoded)
        }
    }

    /** Invalidates every key even if `NonCancellable` code fails; returns the first failure, with the rest suppressed. */
    private suspend fun invalidateAll(encoded: List<String>): Throwable? =
        // Caller's dispatcher kept: invalidation completes and `write` returns its result; a new dispatcher would not.
        withContext(NonCancellable) {
            var failure: Throwable? = null
            for (key in encoded) {
                try {
                    checkpoints.beforeInvalidate(key)
                    drop(key)
                } catch (error: Throwable) {
                    val first = failure
                    if (first == null) {
                        failure = error
                    } else if (first !== error) {
                        first.addSuppressed(error)
                    }
                }
            }
            failure
        }

    private suspend fun load(
        encoded: String,
        key: K,
        deadline: SourceDeadline,
    ): V? {
        val mark = marks.read(encoded)
        checkpoints.afterMark(encoded)
        val loaded = deadline.around { source(key) }
        checkpoints.afterSource(encoded)
        val value = loaded ?: return null
        storeInLocal(encoded, value, mark)
        return value
    }

    /**
     * §3's `storeInL1(mark)`. Checking the mark and storing are one step under the lock of the mark, so the second check
     * of the algorithm, which exists because Caffeine cannot do both at once, is not needed.
     */
    private suspend fun storeInLocal(
        encoded: String,
        value: V,
        mark: Long,
    ) {
        if (marks.read(encoded) != mark) return
        checkpoints.beforeStore(encoded)
        marks.withStripe(encoded) {
            if (marks.read(encoded) == mark) {
                checkpoints.insideStore(encoded)
                local.put(encoded, value, options.ttl)
            }
        }
        checkpoints.afterStore(encoded)
    }

    private fun encode(key: K): String {
        if (closed.get()) throw closedException()
        val encoded = keyFunction(key)
        requireValidKeyText(encoded)
        return encoded
    }

    private companion object {
        fun closedException() = IllegalStateException("SmartCaches is closed")
    }
}
