// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.InvalidationFailedException
import io.github.edgar2701.smartcache.LoadTimeoutException
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCacheException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * The cache of `remote` and `tiered` modes: L2, with one load per key and instance, and in `tiered` also L1 and the
 * notices (§3's `get`, `put`, `invalidate` and `write`). `remote` is the same without L1 ([ResolvedOptions.localTtl]
 * is `null`) and with a [notify] that does nothing.
 *
 * **Valkey down (§3.2).** An order to L2 that gets no answer ([L2StoreException.unavailable]: a lost connection or
 * `requestTimeout`) puts the whole instance in outage mode ([outage]), and the operation ends without error. While it
 * lasts no operation calls Valkey: `get` reads memory and then the source, and keeps what it loads in memory for
 * `outageTtl`; `put` keeps the value in memory for `outageTtl`; `put`, `invalidate` and `write` note their keys as
 * pending, which the recovery deletes from L2. In `remote` the memory exists only when `outageTtl` is set (decision F),
 * and it is read only during the outage, or for a leftover or undeleted key (§3.2). A `put`, `invalidate` or `write`
 * whose order timed out is pending too: it may have been applied or not.
 *
 * **Valkey refuses an order** (data or permissions, not [L2StoreException.unavailable]): it is a failure of that
 * operation and of nothing else. A load logs it and goes on with the source; it keeps the loaded value in L1 only if
 * L2 has it (a value read from L2, or a SET that wrote). The line of such a refusal is limited ([RefusalWarnings]).
 * `put`, `invalidate` and `write` throw [SmartCacheException]
 * after trying ([InvalidationFailedException] from a `write` whose block completed), and in `tiered` the notice is
 * published all the same. The key of such a `put`, `invalidate` or `write` is left undeleted: its `DEL` is retried, and
 * meanwhile its `get` behaves as during an outage (§3.2).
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
    /** The name of the cache, for the pending keys of [outage]. */
    override val name: String,
    /** The outage mode of the instance, shared by its caches (§3.2). */
    private val outage: OutageMode,
    /**
     * Publishes the notice of the text of a key, after it was written or deleted in L2. It never throws: a failure is
     * logged by whoever provides it (§3.1). In `remote` it does nothing.
     */
    private val notify: suspend (encoded: String) -> Unit = {},
) : SmartCache<K, V>,
    ManagedCache {
    private val marks = Marks()

    override val ttl: Duration get() = options.ttl

    /** Whether this is `tiered`: L1 in normal mode too. */
    private val tiered = options.localTtl != null

    /**
     * The memory: L1 in `tiered` (entries live [ResolvedOptions.localTtl], or `outageTtl` when stored during an outage);
     * in `remote` only with `outageTtl`, and used only during an outage or for a leftover or undeleted key.
     */
    private val local: LocalCache? =
        if (tiered || options.outageTtl != null) LocalCache(options.maxEntries, runtime.ticker, runtime.executor) else null
    private val flights =
        SingleFlight(
            scope,
            loadTimeout = options.loadTimeout,
            timerDispatcher = runtime.timerDispatcher,
            timeoutError = { LoadTimeoutException("The load did not finish within loadTimeout") },
            closedError = ::closedException,
            sourceCancelledError = { cancellation ->
                SmartCacheException("The source of truth threw a CancellationException while the load was active", cancellation)
            },
            afterJoin = runtime.checkpoints.afterJoin,
        )
    private val checkpoints = runtime.checkpoints
    private val refusals = RefusalWarnings(runtime.ticker, runtime.logger)

    override suspend fun get(key: K): V? {
        val encoded = encode(key)
        if (tiered || outage.skipsL2(name, encoded)) {
            @Suppress("UNCHECKED_CAST")
            (local?.getIfPresent(encoded) as V?)?.let { return it }
        }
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
        invalidateAll(encoded)?.let { throw afterCompletedBlock(it) }
        return result
    }

    /**
     * The failure of the invalidation once the block of `write` completed: a refusal of Valkey becomes an
     * [InvalidationFailedException], with the same suppressed failures; anything else (an `Error`) stays as it is.
     */
    private fun afterCompletedBlock(failure: Throwable): Throwable {
        if (failure !is SmartCacheException) return failure
        val completed = InvalidationFailedException("The write block completed, but invalidating failed. ${failure.message}")
        failure.suppressed.forEach(completed::addSuppressed)
        return completed
    }

    override suspend fun invalidate(key: K) {
        invalidateEncoded(encode(key))
    }

    /**
     * §3's `put`: drop, SET in L2 (never in L1), and always drop again and publish. During an outage, or when the SET
     * gets no answer, §3.2's instead: the key is pending and the value stays in memory for `outageTtl`.
     */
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
        // One step with the drop, so that the mark hears of every later change of the key. Without memory there is
        // nothing to keep the value in, and no mark.
        val mark =
            marks.withStripe(encoded) {
                drop(encoded)
                if (options.outageTtl != null) marks.open(encoded) else null
            }
        // The order goes on after a cancelled caller, so from the moment it starts it is the one that closes the mark.
        var ordered = false
        val failure =
            try {
                if (outage.isDown && putDuringOutage(encoded, value, mark)) return
                // Apart from the caller: once ordered, the SET and what follows it happen even if the caller is cancelled.
                // The failure is returned, not thrown, so that the caller gets the exception itself and not a copy with a cause.
                outage.apart(name, encoded) {
                    ordered = true
                    try {
                        orderSet(encoded, value, bytes, mark)
                    } finally {
                        mark?.let(marks::close)
                    }
                }
            } finally {
                if (!ordered) mark?.let(marks::close)
            }
        failure?.let { throw it }
    }

    /** The SET of a `put` and what follows it. Returns the failure for the caller. */
    private suspend fun orderSet(
        encoded: String,
        value: V,
        bytes: ByteArray,
        mark: Marks.Mark?,
    ): SmartCacheException? {
        var failure: SmartCacheException? = null
        var pended = false
        try {
            // Without an answer the SET may have been applied or not: the recovery deletes the key.
            pended = !outage.deliver(name, encoded) { l2.set(l2KeyPrefix + encoded, bytes, options.ttl, onlyIfAbsent = false) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: L2StoreException) {
            failure = SmartCacheException("Storing the value in Valkey failed: ${error.reason}")
        } catch (error: Exception) {
            failure = SmartCacheException("Storing the value in Valkey failed: ${error.javaClass.simpleName}")
        } finally {
            // Always, as §3 says: a load that opened its mark between the first drop and the SET must not store. The
            // mark of this `put` stays as it was: it still tells whether anybody else changed the key.
            drop(encoded, keeping = mark)
            // No notices during an outage: the recovery publishes the one of this key.
            if (!pended) publish(encoded)
        }
        if (pended) mark?.let { storePut(encoded, value, it) }
        return failure
    }

    /**
     * §3.2's `put` during an outage, after the drop: the key is pending and the value stays in memory for `outageTtl`.
     * `false` if the recovery switched to normal mode meanwhile; then the caller goes to Valkey.
     */
    private suspend fun putDuringOutage(
        encoded: String,
        value: V,
        mark: Marks.Mark?,
    ): Boolean {
        checkpoints.beforeNotePending(encoded)
        if (!outage.notePending(name, encoded)) return false
        mark?.let { storePut(encoded, value, it) }
        return true
    }

    /**
     * Keeps the value of a `put` in memory for `outageTtl` if nobody else changed the key since the `put` started. A load
     * that started meanwhile has a current mark too and would replace it, so the store is also a change of the key.
     */
    private suspend fun storePut(
        encoded: String,
        value: V,
        mark: Marks.Mark,
    ) {
        options.outageTtl?.let { storeInLocal(encoded, value, mark, it, isChange = true) }
    }

    /** Empties L1 when the [io.github.edgar2701.smartcache.SmartCaches] closes. */
    override fun clear() {
        local?.invalidateAll()
    }

    override fun changeAllMarks() {
        marks.changeAll()
    }

    override fun clearAfterOutage() {
        // Waits for the stores under way, which checked the outage mode before it ended: what they keep is removed below.
        marks.awaitStores()
        flights.forgetAll()
        local?.invalidateAll()
    }

    override fun clearStoredDuringOutage() {
        // Waits for the stores under way, as above. The loads stay attached: see the interface.
        marks.awaitStores()
        local?.invalidateAll()
    }

    override fun entryCount(): Long = local?.entryCount() ?: 0L

    override fun loadsInFlight(): Int = flights.size

    override fun openMarks(): Int = marks.openCount

    override fun hasThreadWaitingForMark(encoded: String): Boolean = marks.lockOf(encoded).hasQueuedThreads()

    /** §3's "notice received" for a notice of another instance: only `drop`. */
    override fun onNotice(encoded: String) {
        drop(encoded)
    }

    override fun dropKey(encoded: String) {
        drop(encoded)
    }

    /**
     * §3's `drop`: changes the open marks of the key (but [keeping]), detaches the load in flight and removes the entry
     * of L1, in that order.
     */
    private fun drop(
        encoded: String,
        keeping: Marks.Mark? = null,
    ) {
        marks.withStripe(encoded) {
            marks.change(encoded, keeping)
            flights.forget(encoded)
            local?.invalidate(encoded)
        }
    }

    /**
     * Publishes the notice of [encoded], also when the caller was cancelled: the change in L2 may have been applied,
     * and the other instances must hear of it. The wait is that of the line of requests ([RequestLimiter]) and then
     * `requestTimeout`.
     */
    private suspend fun publish(encoded: String) {
        withContext(NonCancellable) { notify(encoded) }
    }

    /**
     * §3's `invalidate`: drop, DEL in L2, and always drop again and publish. During an outage, or when the DEL gets no
     * answer, §3.2's instead: drop, and the key is pending. Throws [SmartCacheException] if Valkey refused the DEL.
     */
    private suspend fun invalidateEncoded(
        encoded: String,
        // Whether the key was already counted for close() ([OutageMode.count]).
        counted: Boolean = false,
    ) {
        var handedOver = false
        try {
            checkpoints.beforeInvalidate(encoded)
            drop(encoded)
            if (outage.isDown) {
                checkpoints.beforeNotePending(encoded)
                if (outage.notePending(name, encoded)) return
            }
            handedOver = true
            orderDelete(encoded, counted)
        } finally {
            if (counted && !handedOver) outage.uncount(name, encoded)
        }
    }

    private suspend fun orderDelete(
        encoded: String,
        counted: Boolean,
    ) {
        // Apart from the caller: once ordered, the DEL and what follows it happen even if the caller is cancelled.
        // The failure is returned, not thrown, so that the caller gets the exception itself and not a copy with a cause.
        val failure =
            outage.apart(name, encoded, counted) {
                var failure: SmartCacheException? = null
                var pended = false
                try {
                    pended = !outage.deliver(name, encoded) { l2.delete(l2KeyPrefix + encoded) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: L2StoreException) {
                    failure = SmartCacheException("Deleting the value from Valkey failed: ${error.reason}")
                } catch (error: Exception) {
                    failure = SmartCacheException("Deleting the value from Valkey failed: ${error.javaClass.simpleName}")
                } finally {
                    drop(encoded)
                    if (!pended) publish(encoded)
                }
                failure
            }
        failure?.let { throw it }
    }

    /**
     * Invalidates every key even if one fails; returns the first failure, with the rest suppressed. Every `DEL` is
     * ordered, and every key counted for close(), before the thread of the caller is needed again: none waits for the
     * answer of another. If nobody waits for the failures, each one is also logged: here when the caller was cancelled,
     * or, for the future of Java, by whoever finds that the future refuses the outcome ([OrderHandover]).
     */
    private suspend fun invalidateAll(encoded: List<String>): Throwable? {
        // Read here: inside NonCancellable the job is always active, so `apart` does not see the cancellation either.
        val caller = currentCoroutineContext()[Job]
        val handover = currentCoroutineContext()[OrderHandover]
        // Caller's dispatcher kept: invalidation completes and `write` returns its result; a new dispatcher would not.
        return withContext(NonCancellable) {
            encoded.forEach { outage.count(name, it) }
            val failures =
                coroutineScope {
                    encoded
                        .map { key ->
                            async(start = CoroutineStart.UNDISPATCHED) {
                                runCatching { invalidateEncoded(key, counted = true) }.exceptionOrNull()
                            }
                        }.awaitAll()
                }
            var failure: Throwable? = null
            val errors = failures.filterNotNull()

            fun report() {
                for (error in errors) {
                    val refusal = error as? SmartCacheException
                    outage.reportAbandoned(error.takeIf { refusal == null }, refusal)
                }
            }
            // It replaces what each order left there: one line per failed key, and no more.
            if (handover != null) {
                handover.unclaimed = ::report
            } else if (caller?.isActive == false) {
                report()
            }
            for (error in errors) {
                val first = failure
                if (first == null) {
                    failure = error
                } else if (first !== error) {
                    first.addSuppressed(error)
                }
            }
            checkpoints.afterInvalidation()
            failure
        }
    }

    /**
     * §3's `get` after the single flight: read L2; on a miss ask the source and store with `SET NX` (without `NX` over
     * unreadable bytes), which is not sent if the mark changed, the key has an uncompleted write or, without `NX`, an
     * order of the key is under way in this instance; in `tiered`, keep in L1 what L2 holds if the mark did not change.
     * During an outage, for a leftover or undeleted key, or once an order of this load gets no answer, §3.2's instead
     * ([loadDuringOutage]).
     */
    private suspend fun load(
        encoded: String,
        key: K,
        deadline: SourceDeadline,
    ): V? = marks.during(encoded) { mark -> loadUnder(mark, encoded, key, deadline) }

    private suspend fun loadUnder(
        mark: Marks.Mark,
        encoded: String,
        key: K,
        deadline: SourceDeadline,
    ): V? {
        checkpoints.afterMark(encoded)
        if (outage.skipsL2(name, encoded)) return loadDuringOutage(encoded, key, deadline, mark)
        val l2Key = l2KeyPrefix + encoded
        var overwrite = false
        val cached =
            try {
                // GLIDE's requestTimeout bounds this read: loadTimeout covers only the source.
                l2.get(l2Key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: L2StoreException) {
                if (error.unavailable) {
                    // Refused for an outage it found: nothing failed now, and the recovery may be over already.
                    if (!error.refusedByOutage) outage.enter(error.reason)
                    return loadDuringOutage(encoded, key, deadline, mark)
                }
                refusals.warn(RefusedOperation.READ, error.reason)
                null
            } catch (error: Exception) {
                refusals.warn(RefusedOperation.READ, error.javaClass.simpleName)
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
                options.localTtl?.let { storeInLocal(encoded, decoded, mark, it) }
                return decoded
            }
        }
        // loadTimeout covers only this call: the reads and writes of L2 are bounded by GLIDE's requestTimeout.
        val loaded = deadline.around(onTimeout = { marks.close(mark) }) { source(key) }
        checkpoints.afterSource(encoded)
        val value = loaded ?: return null
        if (!mark.isCurrent) return value
        checkpoints.beforeStore(encoded)
        val bytes =
            try {
                codec.encode(value)
            } catch (failure: Exception) {
                // The message of the codec's error can hold the value: only the class name is logged.
                runtime.logger.log(
                    System.Logger.Level.WARNING,
                    "A loaded value could not be encoded and is not stored in Valkey: ${failure.javaClass.simpleName}",
                )
                return value
            }
        // Without NX the SET would replace the value of a `put` whose SET is over but whose second drop has not changed
        // the mark yet; its order is still under way. That is looked up first: an order that ends between both checks
        // has already changed the mark. One not yet counted sends its write after this SET. With NX, no lock is needed.
        val isCurrent = { !(overwrite && outage.isUnderWay(name, encoded)) && mark.isCurrent }
        val written =
            try {
                // `false`: NX found another value, which stays, or the SET was not sent because of a change of the key (§3.2).
                // Either way the loaded value is returned without a re-read (§3).
                l2.setLoaded(l2Key, bytes, options.ttl, onlyIfAbsent = !overwrite, isCurrent = isCurrent)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: L2StoreException) {
                if (error.unavailable) {
                    // §3.2 keeps the loaded value in memory for outageTtl, although L2 may not have it.
                    if (!error.refusedByOutage) outage.enter(error.reason)
                    storeDuringOutage(encoded, value, mark)
                    return value
                }
                refusals.warn(RefusedOperation.STORE, error.reason)
                false
            } catch (error: Exception) {
                refusals.warn(RefusedOperation.STORE, error.javaClass.simpleName)
                false
            }
        checkpoints.afterL2Set(encoded)
        // In normal mode L1 keeps a loaded value only if L2 has it: not if the SET was not sent, NX found another value or
        // Valkey refused it.
        if (written) options.localTtl?.let { storeInLocal(encoded, value, mark, it) }
        if (!tiered) checkpoints.afterStore(encoded)
        return value
    }

    /**
     * §3.2's `get` during an outage, or for a leftover or undeleted key: the source, and memory for `outageTtl` if there
     * is memory. Never Valkey.
     */
    private suspend fun loadDuringOutage(
        encoded: String,
        key: K,
        deadline: SourceDeadline,
        mark: Marks.Mark,
    ): V? {
        val loaded = deadline.around(onTimeout = { marks.close(mark) }) { source(key) }
        checkpoints.afterSource(encoded)
        val value = loaded ?: return null
        storeDuringOutage(encoded, value, mark)
        return value
    }

    /**
     * Keeps the loaded [value] in memory for `outageTtl` if the mark did not change and, in that same step, the key still
     * skips L2: the instance is down, or the key is leftover or undeleted. A load that opened its mark during the
     * recovery would otherwise keep in normal mode a value that L2 does not have. In `remote` without `outageTtl`,
     * nothing.
     */
    private suspend fun storeDuringOutage(
        encoded: String,
        value: V,
        mark: Marks.Mark,
    ) {
        options.outageTtl?.let { ttl ->
            storeInLocal(encoded, value, mark, ttl, onlyIf = { outage.skipsL2(name, encoded) })
        }
    }

    /**
     * §3's `storeInL1(mark)`, with the lifetime [ttl] (`localTtl`, or `outageTtl` during an outage). Checking the mark and
     * storing are one step under the lock of the mark, which `drop` takes too, so a notice that arrives while the value
     * is stored waits and then removes it: the second check of the algorithm is not needed. With [isChange] (a `put`),
     * that same step also changes the key, so the loads under way store nothing over it. [onlyIf] is checked in that step
     * too; it may take the lock of the outage mode, under which no lock of a key is ever taken.
     */
    private suspend fun storeInLocal(
        encoded: String,
        value: V,
        mark: Marks.Mark,
        ttl: Duration,
        isChange: Boolean = false,
        onlyIf: () -> Boolean = { true },
    ) {
        val l1 = local ?: return
        if (!mark.isCurrent) return
        checkpoints.beforeLocalStore(encoded)
        marks.withStripe(encoded) {
            if (mark.isCurrent && onlyIf()) {
                checkpoints.insideStore(encoded)
                if (isChange) {
                    marks.change(encoded)
                    flights.forget(encoded)
                }
                l1.put(encoded, value, ttl)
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
