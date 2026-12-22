// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.LoadTimeoutException
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCacheException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * The cache of `remote` mode: L2 only, with one load per key and instance (§3's `get` without L1 and without notices).
 * Tasks 5 and 6 add L1, invalidation messages and outage mode around the same steps; until task 6 an L2 that fails
 * behaves as the plan says for task 4: a failing read or store falls back to the source, and a failing `put`,
 * `invalidate` or `write` throws [SmartCacheException] after trying.
 *
 * Nothing that reaches a log or an exception holds a key, a value or a password: of a failure only the class name
 * is kept, and the original is never attached.
 */
internal class RemoteSmartCache<K : Any, V : Any>(
    private val keyFunction: (K) -> String,
    private val source: suspend (K) -> V?,
    private val options: ResolvedOptions,
    private val runtime: CacheRuntime,
    scope: CoroutineScope,
    private val closed: AtomicBoolean,
    private val l2: L2Store,
    /** `prefix:cache:`; the key in Valkey is this plus the text of the key (no braces: no cluster hash tags). */
    private val l2KeyPrefix: String,
    /** Built once, when the cache is created. */
    private val codec: ValueCodec<V>,
) : SmartCache<K, V>,
    ManagedCache {
    private val marks = Marks()
    private val flights =
        SingleFlight(
            scope,
            loadTimeout = options.loadTimeout,
            timerDispatcher = runtime.timerDispatcher,
            // The late load must store nothing: changing the mark is enough, `load` checks it before the SET.
            onTimeout = { encoded -> marks.withStripe(encoded) { marks.bump(encoded) } },
            timeoutError = { LoadTimeoutException("The load did not finish within loadTimeout") },
            closedError = ::closedException,
            sourceCancelledError = { cancellation ->
                SmartCacheException("The source of truth threw a CancellationException while the load was active", cancellation)
            },
        )
    private val checkpoints = runtime.checkpoints
    private val logger = runtime.logger

    override suspend fun get(key: K): V? {
        val encoded = encode(key)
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
        invalidateEncoded(encode(key))
    }

    override suspend fun put(
        key: K,
        value: V,
    ) {
        val encoded = encode(key)
        val bytes =
            try {
                codec.encode(value)
            } catch (failure: Exception) {
                // The message of the codec's error can hold the value: it is not attached.
                throw SmartCacheException("The value could not be encoded: ${failure.javaClass.simpleName}")
            }
        drop(encoded)
        var failure: SmartCacheException? = null
        try {
            l2.set(l2KeyPrefix + encoded, bytes, options.ttl, onlyIfAbsent = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure = SmartCacheException("Storing the value in Valkey failed: ${reasonOf(error)}")
        } finally {
            // Always, as §3 says: a load that read its mark between the first drop and the SET must not store.
            drop(encoded)
        }
        failure?.let { throw it }
    }

    /** Nothing in memory: only the marks and the flights. */
    override fun clear() = Unit

    override fun entryCount(): Long = 0L

    override fun loadsInFlight(): Int = flights.size

    override fun hasThreadWaitingForMark(encoded: String): Boolean = marks.lockOf(encoded).hasQueuedThreads()

    /** §3's `drop` without L1: increments the mark and detaches the load in flight, in that order. */
    private fun drop(encoded: String) {
        marks.withStripe(encoded) {
            marks.bump(encoded)
            flights.forget(encoded)
        }
    }

    /** §3's `invalidate`: drop, DEL in L2, and always drop again. Throws [SmartCacheException] if the DEL failed. */
    private suspend fun invalidateEncoded(encoded: String) {
        checkpoints.beforeInvalidate(encoded)
        drop(encoded)
        var failure: SmartCacheException? = null
        try {
            l2.delete(l2KeyPrefix + encoded)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure = SmartCacheException("Deleting the value from Valkey failed: ${reasonOf(error)}")
        } finally {
            drop(encoded)
        }
        failure?.let { throw it }
    }

    /** Invalidates every key even if one fails; returns the first failure, with the rest suppressed. */
    private suspend fun invalidateAll(encoded: List<String>): Throwable? =
        // Caller's dispatcher kept: invalidation completes and `write` returns its result; a new dispatcher would not.
        withContext(NonCancellable) {
            var failure: Throwable? = null
            for (key in encoded) {
                try {
                    invalidateEncoded(key)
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

    /** §3's `get` after the single flight: read L2; on a miss ask the source and store with `SET NX`. */
    private suspend fun load(
        encoded: String,
        key: K,
        deadline: SourceDeadline,
    ): V? {
        val mark = marks.read(encoded)
        checkpoints.afterMark(encoded)
        val l2Key = l2KeyPrefix + encoded
        var overwrite = false
        val cached =
            try {
                l2.get(l2Key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                warn("Reading from Valkey failed, the source of truth is used: ${reasonOf(error)}")
                null
            }
        if (cached != null) {
            try {
                return codec.decode(cached)
            } catch (_: UnreadableValueException) {
                // Unreadable bytes count as absent, and the new value overwrites them (no NX).
                overwrite = true
            }
        }
        // loadTimeout covers only this call: the reads and writes of L2 are bounded by GLIDE's requestTimeout.
        val loaded = deadline.around { source(key) }
        checkpoints.afterSource(encoded)
        val value = loaded ?: return null
        if (marks.read(encoded) != mark) return value
        checkpoints.beforeStore(encoded)
        val bytes =
            try {
                codec.encode(value)
            } catch (failure: Exception) {
                // The message of the codec's error can hold the value: only the class name is logged.
                warn("A loaded value could not be encoded and is not stored in Valkey: ${failure.javaClass.simpleName}")
                return value
            }
        try {
            // `false` means NX found another value: it stays, and the loaded value is returned without a re-read (§3).
            l2.set(l2Key, bytes, options.ttl, onlyIfAbsent = !overwrite)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            warn("Storing the loaded value in Valkey failed: ${reasonOf(error)}")
        }
        checkpoints.afterStore(encoded)
        return value
    }

    private fun encode(key: K): String {
        if (closed.get()) throw closedException()
        val encoded = keyFunction(key)
        require(encoded.isNotEmpty()) { "A key cannot be converted to an empty text" }
        return encoded
    }

    private fun warn(message: String) {
        logger.log(System.Logger.Level.WARNING, message)
    }

    private companion object {
        fun closedException() = IllegalStateException("SmartCaches is closed")

        /** The only thing kept of a failure of L2: a class name. Never its message or its cause. */
        fun reasonOf(error: Exception): String = (error as? L2StoreException)?.reason ?: error.javaClass.simpleName
    }
}
