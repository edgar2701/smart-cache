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
 * The cache of `remote` and `tiered` modes: L2, with one load per key and instance, and in `tiered` also L1 and the
 * notices (§3's `get`, `put`, `invalidate` and `write`). `remote` is the same without L1 ([ResolvedOptions.localTtl]
 * is `null`) and with a [notify] that does nothing.
 *
 * Until task 6 an L2 that fails behaves as the plan says for task 4: a failing read or store falls back to the source,
 * and a failing `put`, `invalidate` or `write` throws [SmartCacheException] after trying. In `tiered` the notice is
 * published all the same, and L1 only keeps a loaded value once L2 has it (a value read from L2, or a SET that wrote).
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
    /**
     * Publishes the notice of the text of a key, after it was written or deleted in L2. It never throws: a failure is
     * logged by whoever provides it (§3.1). In `remote` it does nothing.
     */
    private val notify: suspend (encoded: String) -> Unit = {},
) : SmartCache<K, V>,
    ManagedCache {
    private val marks = Marks()

    /** L1, only in `tiered`; its entries live [ResolvedOptions.localTtl]. */
    private val local: LocalCache? = options.localTtl?.let { LocalCache(options.maxEntries, runtime.ticker, runtime.executor) }
    private val flights =
        SingleFlight(
            scope,
            loadTimeout = options.loadTimeout,
            timerDispatcher = runtime.timerDispatcher,
            // The late load must store nothing: changing the mark is enough, `load` checks it before the SET and L1.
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
        (local?.getIfPresent(encoded) as V?)?.let { return it }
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

    /** §3's `put`: drop, SET in L2 (never in L1), and always drop again and publish. */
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
            publish(encoded)
        }
        failure?.let { throw it }
    }

    /** Empties L1 when the [io.github.edgar2701.smartcache.SmartCaches] closes. */
    override fun clear() {
        local?.invalidateAll()
    }

    override fun entryCount(): Long = local?.entryCount() ?: 0L

    override fun loadsInFlight(): Int = flights.size

    override fun hasThreadWaitingForMark(encoded: String): Boolean = marks.lockOf(encoded).hasQueuedThreads()

    /** §3's "aviso recibido" for a notice of another instance: only `drop`. */
    override fun onNotice(encoded: String) {
        drop(encoded)
    }

    /** §3's `drop`: increments the mark, detaches the load in flight and removes the entry of L1, in that order. */
    private fun drop(encoded: String) {
        marks.withStripe(encoded) {
            marks.bump(encoded)
            flights.forget(encoded)
            local?.invalidate(encoded)
        }
    }

    /**
     * Publishes the notice of [encoded], also when the caller was cancelled: the change in L2 may have been applied,
     * and the other instances must hear of it. GLIDE's `requestTimeout` bounds the wait.
     */
    private suspend fun publish(encoded: String) {
        withContext(NonCancellable) { notify(encoded) }
    }

    /**
     * §3's `invalidate`: drop, DEL in L2, and always drop again and publish. Throws [SmartCacheException] if the DEL
     * failed.
     */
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
            publish(encoded)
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

    /**
     * §3's `get` after the single flight: read L2; on a miss ask the source and store with `SET NX`; in `tiered`, keep
     * in L1 what L2 holds if the mark did not change.
     */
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
                // GLIDE's requestTimeout bounds this read: loadTimeout covers only the source.
                l2.get(l2Key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                warn("Reading from Valkey failed, the source of truth is used: ${reasonOf(error)}")
                null
            }
        if (cached != null) {
            val decoded =
                try {
                    codec.decode(cached)
                } catch (_: UnreadableValueException) {
                    // Unreadable bytes count as absent, and the new value overwrites them (no NX).
                    overwrite = true
                    null
                }
            if (decoded != null) {
                storeInLocal(encoded, decoded, mark)
                return decoded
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
        val written =
            try {
                // `false` means NX found another value: it stays, and the loaded value is returned without a re-read (§3).
                l2.set(l2Key, bytes, options.ttl, onlyIfAbsent = !overwrite)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                warn("Storing the loaded value in Valkey failed: ${reasonOf(error)}")
                false
            }
        if (written) storeInLocal(encoded, value, mark)
        if (local == null) checkpoints.afterStore(encoded)
        return value
    }

    /**
     * §3's `guardarEnL1(mark)`, only in `tiered`. Checking the mark and storing are one step under the lock of the mark,
     * which `drop` takes too, so a notice that arrives while the value is stored waits and then removes it: the second
     * check of the algorithm is not needed.
     */
    private suspend fun storeInLocal(
        encoded: String,
        value: V,
        mark: Long,
    ) {
        val l1 = local ?: return
        val localTtl = options.localTtl ?: return
        if (marks.read(encoded) != mark) return
        checkpoints.beforeLocalStore(encoded)
        marks.withStripe(encoded) {
            if (marks.read(encoded) == mark) {
                checkpoints.insideStore(encoded)
                l1.put(encoded, value, localTtl)
            }
        }
        checkpoints.afterStore(encoded)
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
