// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.SmartCacheException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The steps of the recovery of §3.2, for [Checkpoints.beforeRecoveryStep]. */
internal enum class RecoveryStep { DELETE_PENDING, BUMP_MARKS, CLEAR_MEMORY, SWITCH }

internal object OutageLimits {
    /** How often the probe asks Valkey while it is down (§3.2). */
    val PROBE_INTERVAL: Duration = 5.seconds

    /** The most pending keys an instance keeps (§3.2). */
    const val PENDING_LIMIT = 100_000
}

/**
 * In the context of an `invalidate`, `put` or `write` whose caller learns the outcome from something that can refuse it,
 * the future of Java: it can be cancelled or completed from outside at any moment until the outcome is handed over, so
 * nothing before that can decide whether to log a failure. [OutageMode.apart], and after it the invalidation of `write`,
 * leave that in [unclaimed], for whoever finds the outcome refused.
 */
internal class OrderHandover : AbstractCoroutineContextElement(Key) {
    var unclaimed: (() -> Unit)? = null

    companion object Key : CoroutineContext.Key<OrderHandover>
}

/** How often `close()` looks whether what was under way reached Valkey. */
private const val CLOSE_POLL_MILLIS = 5L

/**
 * The outage mode of §3.2, one per [io.github.edgar2701.smartcache.SmartCaches], shared by its caches.
 *
 * **State.** [isDown], and the pending keys: a set of (cache, key) changed while Valkey was down (or by an order whose
 * answer timed out, which may or may not have been applied), at most [OutageLimits.PENDING_LIMIT]. One lock guards
 * both: noting a pending key ([notePending], [recordFailure]) and switching back to normal mode are one step each under
 * it, so a key noted while the recovery runs is never lost. Nothing calls Valkey, the source or a listener with the
 * lock held, and nothing suspends inside it.
 *
 * **Probe.** On entering, a coroutine in the scope of the instance waits [OutageLimits.PROBE_INTERVAL], asks [probe]
 * (`PING`, and in `tiered` the subscription when it is missing), and if Valkey answers runs the recovery; otherwise it
 * waits again. `close()` cancels the scope, and with it the probe. Its requests and those of the recovery take no turn
 * and do not wait in line ([RecoveryTraffic]); a write of the recovery does wait behind the uncompleted write of its key
 * ([RequestLimiter]).
 *
 * **Recovery**, in the order of §3.2:
 * 1. Take the pending keys (the set is emptied), and for each one `DEL` it in L2 and publish its notice. If Valkey does
 *    not answer, the keys not yet done go back to the set and the instance stays down. An order Valkey refuses (data or
 *    permissions) is logged and that key is dropped: it would fail the same way in normal mode.
 * 2. Increment every mark of every cache, each under its own lock, and only then empty the memories and detach the
 *    loads in flight: a load that began during the outage no longer stores anything.
 * 3. Under the lock: if no key was noted meanwhile, go back to normal mode; otherwise repeat from 1.
 *
 * One line in the log on entering (WARNING) and one on leaving (INFO), one WARNING if the pending keys overflow, and
 * one WARNING per class name of a probe failure that is not a Valkey that does not answer. None holds a key, a value or
 * a password.
 */
internal class OutageMode(
    private val scope: CoroutineScope,
    private val l2: L2Store,
    private val bus: InvalidationBus?,
    /** `prefix:`; the key in Valkey of a pending key is this, its cache, `:` and its text. */
    private val keyPrefix: String,
    /** The notice of a pending key, as [InvalidationMessage.encode] gives it. */
    private val notice: (cache: String, encoded: String) -> String,
    /** Every cache of the instance, for step 2. */
    private val caches: () -> List<ManagedCache>,
    private val checkpoints: Checkpoints,
    private val logger: System.Logger,
) : OutageGate {
    private data class Pending(
        val cache: String,
        val encoded: String,
    )

    private val lock = Any()

    @Volatile private var down = false

    /** Set by [close]: from then on nothing enters outage mode, and no line says so. */
    @Volatile private var closing = false

    /** The keys of the orders and notices under way, with how many of each; guarded by [lock]. */
    private val sending = HashMap<Pending, Int>()

    /** The keys that the recovery took from [pending] and has not deleted yet; guarded by [lock]. */
    private val recovering = HashSet<Pending>()

    /** Set at the end of [close], and whether its warning, or the one of a later change, was logged; guarded by [lock]. */
    private var closed = false
    private var warned = false

    /** Whether the line of a notice lost after [close] was logged; guarded by [lock]. */
    private var noticeLossLogged = false

    /** Where the orders run, so that cancelling a caller does not cancel what it already ordered ([apart]). */
    private val orders = CoroutineScope(SupervisorJob())
    private val pending = LinkedHashSet<Pending>()
    private var overflowLogged = false

    /** Whether the instance is in outage mode. Read without the lock: [notePending] checks it again under the lock. */
    override val isDown: Boolean get() = down

    /** A request with no answer, whoever was waiting for it, as [enter]. */
    override fun noAnswer(reason: String) {
        enter(reason)
    }

    val pendingCount: Int get() = synchronized(lock) { pending.size }

    /** Enters outage mode after a failure of class [reason], or at startup when Valkey did not answer. */
    fun enter(
        reason: String,
        atStartup: Boolean = false,
    ) {
        synchronized(lock) { enterLocked(reason, atStartup) }
    }

    /** An order to L2 about [encoded] of [cache] got no answer: enter outage mode and keep the key as pending. */
    fun recordFailure(
        cache: String,
        encoded: String,
        reason: String,
    ) {
        synchronized(lock) {
            enterLocked(reason, atStartup = false)
            addLocked(Pending(cache, encoded))
        }
    }

    /**
     * Keeps [encoded] of [cache] as pending if the instance is still down, and says so. `false` means that the recovery
     * already switched to normal mode: the caller must go to Valkey instead.
     */
    fun notePending(
        cache: String,
        encoded: String,
    ): Boolean = noteIfDown(cache, encoded, unsent = true)

    /** [notePending]; [unsent] is false when only the notice of the change was not sent. */
    private fun noteIfDown(
        cache: String,
        encoded: String,
        unsent: Boolean,
    ): Boolean =
        synchronized(lock) {
            if (!down) return false
            addLocked(Pending(cache, encoded), unsent)
            true
        }

    /**
     * Runs [block], the order about [encoded] of [cache] and what follows it, apart from the caller: a caller that is
     * cancelled stops waiting, and [block] goes on. [block] starts before this first suspends, so its order is given in
     * any case, and resumes on whichever thread completes it: what follows does not wait for a thread of the caller,
     * which `close()` may be blocking. [block] returns the failure for the caller; if the caller no longer waits, it is
     * logged. [counted]: the key was already counted ([count]).
     */
    suspend fun apart(
        cache: String,
        encoded: String,
        counted: Boolean = false,
        block: suspend () -> SmartCacheException?,
    ): SmartCacheException? {
        if (!counted) count(cache, encoded)
        val context = currentCoroutineContext().minusKey(Job) + Dispatchers.Unconfined
        var result: SmartCacheException? = null
        val order =
            orders.async(context, CoroutineStart.UNDISPATCHED) {
                try {
                    result = block()
                } finally {
                    uncount(cache, encoded)
                }
            }
        val handover = currentCoroutineContext()[OrderHandover]
        try {
            order.await()
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive) order.invokeOnCompletion { reportAbandoned(it, result) }
            throw cancelled
        } catch (failure: Throwable) {
            handOver(handover) { reportAbandoned(failure, null) }
            throw failure
        }
        handOver(handover) { reportAbandoned(null, result) }
        checkpoints.afterOrder(encoded)
        return result
    }

    /**
     * Leaves [report] to whoever hands the outcome to the caller ([OrderHandover]), or else runs it now if the caller is
     * cancelled: an order that was already over does not suspend `await`, which then does not see the cancellation.
     */
    private suspend fun handOver(
        handover: OrderHandover?,
        report: () -> Unit,
    ) {
        if (handover != null) {
            handover.unclaimed = report
        } else if (!currentCoroutineContext().isActive) {
            report()
        }
    }

    /** Logs the failure of an order that nobody waits for: [thrown], or else [failure]; a cancellation is not one. */
    fun reportAbandoned(
        thrown: Throwable?,
        failure: SmartCacheException?,
    ) {
        // Both texts hold only class names, never a key or a value.
        val what =
            when {
                thrown is CancellationException -> return
                thrown != null -> thrown.javaClass.simpleName
                else -> failure?.message ?: return
            }
        logger.log(System.Logger.Level.WARNING, "An order whose caller had stopped waiting failed: $what")
    }

    /** Counts [encoded] of [cache] as under way, for [close], until [uncount]. */
    fun count(
        cache: String,
        encoded: String,
    ) {
        synchronized(lock) { sending.merge(Pending(cache, encoded), 1, Int::plus) }
    }

    fun uncount(
        cache: String,
        encoded: String,
    ) {
        synchronized(lock) { sending.computeIfPresent(Pending(cache, encoded)) { _, count -> (count - 1).takeIf { it > 0 } } }
    }

    /**
     * Sends [order], the `DEL` or `SET` of [encoded] in [cache]. `false` if it got no answer or was not sent: the key is
     * then pending and the instance in outage mode. A refusal of Valkey is thrown. Call it in [apart].
     */
    suspend fun deliver(
        cache: String,
        encoded: String,
        order: suspend () -> Unit,
    ): Boolean {
        while (true) {
            try {
                order()
                return true
            } catch (failure: L2StoreException) {
                if (!failure.unavailable) throw failure
                if (!failure.refusedByOutage) {
                    recordFailure(cache, encoded, failure.reason)
                    return false
                }
                // Refused while the instance was down. If it recovered meanwhile, send it again: nothing failed.
                if (notePending(cache, encoded)) return false
            }
        }
    }

    /**
     * Sends [notice], the publication for [encoded] in [cache]. In outage mode, or closing, a notice that did not get
     * through leaves its key pending, without a line in the log: the recovery deletes it again and publishes it. Any
     * other failure is thrown, for the caller to log. Call it where the caller cannot be cancelled.
     */
    suspend fun deliverNotice(
        cache: String,
        encoded: String,
        notice: suspend () -> Unit,
    ) {
        count(cache, encoded)
        try {
            while (true) {
                try {
                    notice()
                    break
                } catch (failure: L2StoreException) {
                    if (!failure.unavailable) throw failure
                    if (noteIfDown(cache, encoded, unsent = false)) break
                    if (closing) {
                        synchronized(lock) { addLocked(Pending(cache, encoded), unsent = false) }
                        break
                    }
                    if (!failure.refusedByOutage) throw failure
                }
            }
        } finally {
            uncount(cache, encoded)
        }
    }

    /**
     * For `close()`, before the client closes: stops entering outage mode and waits, blocking this thread at most [wait],
     * for what is under way to reach Valkey. Logs one warning if some changed keys may not have reached it.
     */
    fun close(wait: Duration) {
        synchronized(lock) { closing = true }
        val start = System.nanoTime()
        var interrupted = false
        while (!interrupted && underWay() && System.nanoTime() - start < wait.inWholeNanoseconds) {
            try {
                Thread.sleep(CLOSE_POLL_MILLIS)
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
        val lost =
            synchronized(lock) {
                closed = true
                val keys = HashSet(sending.keys).apply { addAll(pending) }.apply { addAll(recovering) }
                if (keys.isNotEmpty()) warned = true
                keys.size
            }
        if (lost == 0) return
        logger.log(
            System.Logger.Level.WARNING,
            "Closing with $lost changed keys that Valkey may not have received: it can keep their old values until ttl",
        )
    }

    private fun underWay(): Boolean = synchronized(lock) { sending.isNotEmpty() }

    private fun enterLocked(
        reason: String,
        atStartup: Boolean,
    ) {
        if (down || closing) return
        down = true
        val message =
            if (atStartup) {
                "Valkey did not answer at startup ($reason): starting in outage mode, with memory only, and trying again " +
                    "every ${OutageLimits.PROBE_INTERVAL.inWholeSeconds} s. If it never recovers, check host, port, tls " +
                    "and the ACL permissions of the user"
            } else {
                "Valkey did not answer ($reason): entering outage mode, with memory only, and trying again every " +
                    "${OutageLimits.PROBE_INTERVAL.inWholeSeconds} s"
            }
        logger.log(System.Logger.Level.WARNING, message)
        // Launching only schedules the probe: it runs later, on the dispatcher of the instance, without this lock.
        scope.launch(RecoveryTraffic) { probeUntilRecovered() }
    }

    private fun addLocked(
        key: Pending,
        unsent: Boolean = true,
    ) {
        if (closed && !warned) {
            if (unsent) {
                warned = true
                logger.log(
                    System.Logger.Level.WARNING,
                    "A change made after close() was not sent to Valkey, which can keep the old value until ttl",
                )
            } else if (!noticeLossLogged) {
                noticeLossLogged = true
                logger.log(
                    System.Logger.Level.WARNING,
                    "A notice of a change could not be published after close(): other instances can serve the old value " +
                        "until it expires in their memory",
                )
            }
        }
        if (pending.size >= OutageLimits.PENDING_LIMIT && key !in pending) {
            if (!overflowLogged) {
                overflowLogged = true
                logger.log(
                    System.Logger.Level.WARNING,
                    "More than ${OutageLimits.PENDING_LIMIT} keys changed during the outage: the later ones are not " +
                        "tracked, and Valkey may keep their old values until ttl",
                )
            }
            return
        }
        pending += key
    }

    /**
     * The probe loop of one outage. It survives any failure, an `Error` included: only the cancellation of its scope
     * (`close()`) ends it, besides the recovery. A Valkey that still does not answer is not logged; any other failure
     * (a refused `PING` or `SUBSCRIBE`, a cluster client that cannot connect, an unexpected exception) is logged once
     * per class name and outage, as it can be permanent (a password or a permission changed).
     */
    private suspend fun probeUntilRecovered() {
        val logged = HashSet<String>()
        while (true) {
            delay(OutageLimits.PROBE_INTERVAL)
            try {
                l2.probe()
                bus?.subscribe()
                if (recover()) return
            } catch (cancelled: CancellationException) {
                // Rethrown only when this coroutine is cancelled (close()); any other one is a failure of the probe.
                currentCoroutineContext().ensureActive()
                reportProbeFailure(cancelled, logged)
            } catch (failure: Throwable) {
                reportProbeFailure(failure, logged)
            }
        }
    }

    private fun reportProbeFailure(
        failure: Throwable,
        logged: MutableSet<String>,
    ) {
        if (failure is L2StoreException && failure.unavailable) return
        val reason = (failure as? L2StoreException)?.reason ?: failure.javaClass.simpleName
        if (!logged.add(reason)) return
        logger.log(
            System.Logger.Level.WARNING,
            "The probe of the outage mode failed with $reason, which is not a Valkey that does not answer: still in " +
                "outage mode. Check the credentials, the permissions and the configuration if it lasts",
        )
    }

    /** Steps 1 to 3; `true` once back in normal mode. Throws while Valkey does not answer, keeping the pending keys. */
    private suspend fun recover(): Boolean {
        while (true) {
            checkpoints.beforeRecoveryStep(RecoveryStep.DELETE_PENDING)
            val batch =
                synchronized(lock) {
                    recovering.addAll(pending)
                    pending.toList().also { pending.clear() }
                }
            var done = 0
            try {
                for (key in batch) {
                    deletePending(key)
                    done++
                    synchronized(lock) { recovering.remove(key) }
                }
            } catch (failure: Throwable) {
                synchronized(lock) {
                    batch.subList(done, batch.size).forEach { addLocked(it) }
                    recovering.clear()
                }
                throw failure
            }
            checkpoints.beforeRecoveryStep(RecoveryStep.BUMP_MARKS)
            val all = caches()
            all.forEach { it.bumpAllMarks() }
            checkpoints.beforeRecoveryStep(RecoveryStep.CLEAR_MEMORY)
            all.forEach { it.clearAfterOutage() }
            checkpoints.beforeRecoveryStep(RecoveryStep.SWITCH)
            synchronized(lock) {
                if (pending.isEmpty()) {
                    down = false
                    overflowLogged = false
                    logger.log(System.Logger.Level.INFO, "Valkey answers again: the outage mode ended")
                    return true
                }
            }
        }
    }

    /** Step 1 for one key: `DEL` in L2, then its notice. Only a Valkey that does not answer stops the recovery. */
    private suspend fun deletePending(key: Pending) {
        try {
            l2.delete("$keyPrefix${key.cache}:${key.encoded}")
        } catch (failure: L2StoreException) {
            if (failure.unavailable) throw failure
            warnRefused("Deleting a key changed during the outage", failure.reason)
        }
        if (bus == null) return
        try {
            bus.publish(notice(key.cache, key.encoded))
        } catch (failure: L2StoreException) {
            if (failure.unavailable) throw failure
            warnRefused("Publishing the notice of a key changed during the outage", failure.reason)
        }
    }

    private fun warnRefused(
        what: String,
        reason: String,
    ) {
        logger.log(System.Logger.Level.WARNING, "$what failed: $reason")
    }
}
