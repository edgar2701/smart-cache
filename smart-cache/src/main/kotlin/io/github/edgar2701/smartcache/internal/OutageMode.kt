// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.SmartCacheException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The steps of the recovery of §3.2, for [Checkpoints.beforeRecoveryStep]. */
internal enum class RecoveryStep { DELETE_PENDING, BUMP_MARKS, CLEAR_MEMORY, SWITCH }

internal object OutageLimits {
    /** How often the probe asks Valkey while it is down, and the wait between retry rounds (§3.2). */
    val PROBE_INTERVAL: Duration = 5.seconds

    /** The most pending, leftover and undeleted keys an instance keeps together (§3.2). */
    const val PENDING_LIMIT = 100_000

    /** The most keys the recovery, or the deletion of the leftover keys, has in flight at a time (§3.2). */
    const val KEYS_IN_FLIGHT = 50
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
 * **State.** [isDown], the pending keys (a set of (cache, key) changed while Valkey was down, or by an order whose answer
 * timed out, which may or may not have been applied), the leftover keys and the undeleted keys (both below). The three
 * share the limit [OutageLimits.PENDING_LIMIT], and one lock guards them all: noting a pending key ([notePending],
 * [recordFailure]) and switching back to normal mode are one step each under it, so a key noted while the recovery runs
 * is never lost. Nothing calls Valkey, the source or a listener with the lock held, and nothing suspends inside it.
 *
 * **Probe.** On entering, a coroutine in the scope of the instance waits [OutageLimits.PROBE_INTERVAL], asks [probe]
 * (`PING`, and in `tiered` the subscription when it is missing), and if Valkey answers runs the recovery; otherwise it
 * waits again. `close()` cancels the scope, and with it the probe. Its requests and those of the recovery take no turn
 * and do not wait in line ([RecoveryTraffic]); a write of the recovery does wait behind the uncompleted write of its key
 * ([RequestLimiter]).
 *
 * **Recovery**, in the order of §3.2, a single pass:
 * 1. Take the pending keys (the set is emptied), and `DEL` each one in L2 and publish its notice, at most
 *    [OutageLimits.KEYS_IN_FLIGHT] keys at a time. If Valkey does not answer, it stops at once, every key without both
 *    done goes back to the set and the instance stays down; one whose `DEL` was already answered goes back only to
 *    publish its notice, and only if it fits. A notice Valkey refuses is logged. A `DEL` it refuses (data or
 *    permissions) leaves that key undeleted, and the recovery goes on.
 * 2. Increment every mark of every cache, each under its own lock, and only then empty the memories and detach the
 *    loads in flight: a load that began during the outage no longer stores anything.
 * 3. In one step under the lock: the keys noted meanwhile become leftover keys, and the instance goes back to normal
 *    mode.
 *
 * After the switch, and outside the lock, the memories are emptied again: a load that began after step 2 and stored
 * before the switch left a value that L2 may not have.
 *
 * **Leftover keys** are deleted in the background right after the switch, at most [OutageLimits.KEYS_IN_FLIGHT] at a
 * time; each one deleted is dropped from memory and announced. If Valkey refuses its `DEL`, it becomes undeleted; if it
 * does not answer, a new outage begins and the leftover keys are pending again. They write no line of their own in the
 * log, except that a notice Valkey refuses is logged, as in the recovery.
 *
 * **Undeleted keys.** A key is undeleted when the recovery, or the deletion of the leftover keys, gets its `DEL`
 * refused, or when, in normal mode, the `DEL` of an `invalidate` or `write`, or the `SET` of a `put`, is refused
 * ([deliver]). A refusal does not put or keep the instance down, because Valkey may refuse for a while (a failover) or
 * always (permissions). The retries run in the background, one `DEL` at a time, in rounds that start
 * [OutageLimits.PROBE_INTERVAL] after the previous one ends; there is at most one loop per outage number, the one that
 * first deletes the leftover keys. A retry that succeeds drops the key from memory and publishes its notice.
 *
 * Until a leftover or undeleted key leaves its set, [skipsL2] is true for it: its `get` neither reads nor writes L2. It
 * leaves when its `DEL` in the background succeeds, when a `DEL` or `SET` of it by this instance succeeds, or when the
 * `ttl` of its cache passes (since it became leftover, or since its last refusal by the recovery or by a change). A new
 * outage moves both sets back to pending.
 *
 * One line in the log on entering (WARNING) and one on leaving (INFO), one WARNING when the tracked keys overflow (again
 * only after a recovery, or after no key is left tracked), one WARNING per class name of a probe failure that is not a
 * Valkey that does not answer, one WARNING each time there are undeleted keys where there were none, one INFO when a
 * retry or another order takes out the last undeleted one (not when they expire, and not during an outage), one WARNING
 * each time some undeleted ones expire, and one WARNING per class name of a retry that fails for another cause. None
 * holds a key, a value or a password.
 *
 * **Notice-only keys.** A tracked key is *notice only* when Valkey already accepted its change and only the notice is
 * left: it was noted as pending just for its notice and had no change of its own tracked. Such a key that does not fit
 * when a failed recovery puts it back counts nothing, also after a later recovery sent its `DEL` again. It stays so
 * while it moves between the pending keys, the recovery and the leftover keys, until a new change of it is kept, Valkey
 * refuses a change or `DEL` of it, or it stops being tracked.
 *
 * **Refused changes.** A key is *reported* from the refusal of its change until it is closed, once: deleted, expired or
 * untracked. The reported keys are always tracked ones (pending, being recovered with their `DEL` not answered, leftover
 * or undeleted), so they add no limit. Every change of those four sets that closes a key calls one of [deletedLocked], [expiredLocked] or
 * [untrackedLocked], and every refusal calls [refusedLocked]. What they count goes to [events] and to the line of
 * [RefusedChangeLines].
 *
 * **Events.** The start and the end of an outage are noted in [events] in the same step as they are logged, under the
 * lock, so that they cannot swap; the refused changes are noted under it too. The listener is called later, on the
 * thread of the events.
 */
internal class OutageMode(
    private val scope: CoroutineScope,
    private val l2: L2Store,
    private val bus: InvalidationBus?,
    /** `prefix:`; the key in Valkey of a pending key is this, its cache, `:` and its text. */
    private val keyPrefix: String,
    /** The notice of a pending key, as [InvalidationMessage.encode] gives it. */
    private val notice: (cache: String, encoded: String) -> String,
    /** Every cache of the instance, for steps 2 and 3. */
    private val caches: () -> List<ManagedCache>,
    private val checkpoints: Checkpoints,
    private val logger: System.Logger,
    /** The clock of the deadlines of the leftover and undeleted keys. */
    private val ticker: Ticker = Ticker.systemTicker(),
    /** `null` when no listener is registered. */
    private val events: EventDelivery? = null,
) : OutageGate {
    private data class Pending(
        val cache: String,
        val encoded: String,
    )

    private val lock = Any()

    @Volatile private var down = false

    /** Set by [close]: from then on nothing enters outage mode, and no line says so. */
    @Volatile private var closing = false

    /**
     * The keys of the orders and notices under way, with how many of each, for [close] and [isUnderWay]; guarded by
     * [lock]. An order is counted from before it is handed over until what follows it, its drop included, is done.
     */
    private val sending = HashMap<Pending, Int>()

    /** The keys that the recovery took from [pending] and whose `DEL` has no answer yet; guarded by [lock]. */
    private val recovering = HashSet<Pending>()

    /** Those of them whose `DEL` was answered, accepted or refused: only their notice is left; guarded by [lock]. */
    private val announcing = HashSet<Pending>()

    /** The notice-only keys; each one is in [pending], [recovering], [announcing] or [leftover]; guarded by [lock]. */
    private val noticeOnly = HashSet<Pending>()

    /** Set at the end of [close], and whether its warning, or the one of a later change, was logged; guarded by [lock]. */
    private var closed = false
    private var warned = false

    /** Whether the line of a notice lost after [close] was logged; guarded by [lock]. */
    private var noticeLossLogged = false

    /** Where the orders run, so that cancelling a caller does not cancel what it already ordered ([apart]). */
    private val orders = CoroutineScope(SupervisorJob())
    private val pending = LinkedHashSet<Pending>()
    private var overflowLogged = false

    /**
     * A leftover or undeleted key: when to give up, and its place among those that became one, so that only what was
     * ordered later settles it.
     */
    private class Undeleted(
        val deadline: Long,
        val refusal: Long,
    )

    /** The keys whose old value L2 may still hold because Valkey refused their `DEL` or `SET`; guarded by [lock]. */
    private val undeleted = LinkedHashMap<Pending, Undeleted>()

    /** The keys changed during a recovery and not deleted yet; never also in [undeleted]; guarded by [lock]. */
    private val leftover = LinkedHashMap<Pending, Undeleted>()

    /** The keys counted as refused and not closed yet, and how many there are of each cache; guarded by [lock]. */
    private val reported = HashSet<Pending>()
    private val waiting = HashMap<String, Int>()
    private val lines = RefusedChangeLines(scope, logger)

    /** The last number given to an entry of [undeleted] or [leftover]; written with [lock] held. */
    @Volatile private var refusals = 0L

    /** [down], or [undeleted] or [leftover] is not empty, in one value for [skipsL2]; written with [lock] held. */
    @Volatile private var anyApart = false

    /**
     * The loop of [leftover] and [undeleted] of the current outage number, or `null`, and how many outages there were:
     * a loop of an earlier one stops. Guarded by [lock]; a loop that ends on its own clears [retrying] in the step where
     * it decides to, so that a key added later finds either a loop that will see it or none.
     */
    private var retrying: Job? = null
    private var outages = 0L

    /** Whether the instance is in outage mode. Read without the lock: [notePending] checks it again under the lock. */
    override val isDown: Boolean get() = down

    /**
     * Whether [encoded] of [cache] must not be read from or written to L2 now: the instance is down, or the key is
     * leftover or undeleted. One step: a key that moves between the two is never missed.
     */
    fun skipsL2(
        cache: String,
        encoded: String,
    ): Boolean {
        if (!anyApart) return false
        return down ||
            synchronized(lock) {
                val key = Pending(cache, encoded)
                down || key in undeleted || key in leftover
            }
    }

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

    /**
     * An order to L2 about [encoded] of [cache] got no answer: enter outage mode and keep the key as pending. [unsent] is
     * false when only the notice of the change was not sent. [newChange] is false when nothing changed the key now.
     */
    fun recordFailure(
        cache: String,
        encoded: String,
        reason: String,
        unsent: Boolean = true,
        newChange: Boolean = unsent,
    ) {
        synchronized(lock) {
            enterLocked(reason, atStartup = false)
            noteLocked(Pending(cache, encoded), unsent, newChange)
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
            noteLocked(Pending(cache, encoded), unsent)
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

    /** Whether an order or a notice of [encoded] in [cache] is counted as under way ([count]). */
    fun isUnderWay(
        cache: String,
        encoded: String,
    ): Boolean = synchronized(lock) { Pending(cache, encoded) in sending }

    /**
     * Sends [order], the `DEL` or `SET` of [encoded] in [cache]. `false` if it got no answer or was not sent: the key is
     * then pending and the instance in outage mode. A refusal of Valkey is thrown, after keeping the key as undeleted, or
     * as pending if the instance is down; so is anything else that [order] throws, which counts as a refusal. Call it in
     * [apart]: a `CancellationException` is then never the caller's.
     */
    suspend fun deliver(
        cache: String,
        encoded: String,
        order: suspend () -> Unit,
    ): Boolean {
        while (true) {
            // A key refused after this order was given is not settled by it.
            val before = refusals
            try {
                order()
            } catch (failure: L2StoreException) {
                if (!failure.unavailable) {
                    keepRefusedChange(Pending(cache, encoded), failure.reason)
                    throw failure
                }
                if (!failure.refusedByOutage) {
                    recordFailure(cache, encoded, failure.reason)
                    return false
                }
                // Refused while the instance was down. If it recovered meanwhile, send it again: nothing failed.
                if (notePending(cache, encoded)) return false
                continue
            } catch (failure: Throwable) {
                keepRefusedChange(Pending(cache, encoded), failure.javaClass.simpleName)
                throw failure
            }
            if (anyApart) synchronized(lock) { settleLocked(Pending(cache, encoded), before) }
            return true
        }
    }

    /**
     * Sends [notice], the publication for [encoded] in [cache]. A notice that got no answer leaves its key pending, without
     * a line of its own in the log, and in normal mode enters outage mode: the recovery deletes the key again and publishes
     * it. A refusal is thrown, for the caller to log. Call it where the caller cannot be cancelled.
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
                    if (!failure.refusedByOutage) {
                        recordFailure(cache, encoded, failure.reason, unsent = false)
                        break
                    }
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
                val keys = HashSet(sending.keys).apply { addAll(pending) }.apply { addAll(recovering) }
                keys.addAll(announcing)
                keys.addAll(undeleted.keys)
                keys.addAll(leftover.keys)
                // Nobody will send them any more. The line of this warning tells it, so no line of the refused changes.
                for ((cache, count) in keys.groupingBy { it.cache }.eachCount()) {
                    events?.refusedChanges(cache, untracked = count.toLong(), waiting = 0)
                }
                reported.clear()
                noticeOnly.clear()
                waiting.clear()
                closed = true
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
        anyApart = true
        down = true
        outages++
        retrying?.cancel()
        retrying = null
        apartToPendingLocked()
        val message =
            if (atStartup) {
                "Valkey did not answer at startup ($reason): starting in outage mode, with memory only, and trying again " +
                    "every ${OutageLimits.PROBE_INTERVAL.inWholeSeconds} s. If it never recovers, check host, port, tls, " +
                    "the certificates and the ACL permissions of the user"
            } else {
                "Valkey did not answer ($reason): entering outage mode, with memory only, and trying again every " +
                    "${OutageLimits.PROBE_INTERVAL.inWholeSeconds} s"
            }
        logger.log(System.Logger.Level.WARNING, message)
        try {
            // Launching only schedules the probe: it runs later, on the dispatcher of the instance, without this lock.
            scope.launch(RecoveryTraffic) { probeUntilRecovered() }
        } finally {
            // After the probe, so that nothing about the events prevents the recovery; reported even if that threw.
            events?.outageStarted(atStartup, reason)
        }
    }

    /**
     * A change that got no answer or was not sent. One that does not fit counts as untracked; if its key is reported, it
     * is still being recovered, and stays reported.
     */
    private fun noteLocked(
        key: Pending,
        unsent: Boolean,
        newChange: Boolean = unsent,
    ) {
        if (addLocked(key, unsent)) {
            if (newChange) noticeOnly.remove(key)
        } else if (unsent) {
            countLocked(key.cache, untracked = 1)
        }
    }

    /**
     * Adds [key] to [pending]; `false` if the limit does not let it. Without [unsent] it is added only for its notice,
     * and becomes notice only unless a change of its own is tracked.
     */
    private fun addLocked(
        key: Pending,
        unsent: Boolean = true,
    ): Boolean {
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
        if (fullLocked(key)) return false
        if (!unsent && !hasOwnChangeLocked(key)) noticeOnly += key
        pending += key
        return true
    }

    /** Whether [key] cannot be tracked: [pending], [leftover] and [undeleted] share the limit. Logs the first time. */
    private fun fullLocked(key: Pending): Boolean {
        val tracked = pending.size + leftover.size + undeleted.size
        if (tracked < OutageLimits.PENDING_LIMIT || key in pending || key in leftover || key in undeleted) return false
        if (!overflowLogged) {
            overflowLogged = true
            logger.log(
                System.Logger.Level.WARNING,
                "More than ${OutageLimits.PENDING_LIMIT} changed keys are waiting to be deleted from Valkey: the later " +
                    "ones are not tracked, and Valkey may keep their old values until ttl",
            )
        }
        return true
    }

    private fun hasOwnChangeLocked(key: Pending): Boolean =
        key !in noticeOnly && (key in pending || key in recovering || key in leftover || key in undeleted)

    /** Ends the notice-only state of [key] once it is in none of the sets that can hold such a key. */
    private fun forgetUntrackedLocked(key: Pending) {
        if (key !in pending && key !in recovering && key !in announcing && key !in leftover) noticeOnly.remove(key)
    }

    private fun apartToPendingLocked() {
        pending.addAll(leftover.keys)
        pending.addAll(undeleted.keys)
        leftover.clear()
        undeleted.clear()
    }

    private fun anyKeyApartLocked(): Boolean = undeleted.isNotEmpty() || leftover.isNotEmpty()

    /** Takes [key] out of [leftover] or [undeleted], unless it got its number after [upTo]. */
    private fun settleLocked(
        key: Pending,
        upTo: Long = Long.MAX_VALUE,
    ) {
        val refused = undeleted[key]
        val entry = refused ?: leftover[key] ?: return
        if (entry.refusal > upTo) return
        if (refused == null) leftover.remove(key) else undeleted.remove(key)
        forgetUntrackedLocked(key)
        // A key that is pending too is still tracked: the recovery deletes it, and counts it then.
        if (key !in pending) deletedLocked(key)
        // While down, the line of the end of the outage says what is left.
        if (down) return
        anyApart = anyKeyApartLocked()
        rearmOverflowLocked()
        // Only the refused keys have this line.
        if (refused != null && undeleted.isEmpty()) {
            logger.log(System.Logger.Level.INFO, "No key is left undeleted in Valkey")
        }
    }

    /** In normal mode with no key tracked, the next overflow of the limit is logged again. */
    private fun rearmOverflowLocked() {
        if (!down && !anyKeyApartLocked() && pending.isEmpty()) overflowLogged = false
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
                recover()
                return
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

    /** Steps 1 to 3, once. Throws while Valkey does not answer, keeping the pending keys. */
    private suspend fun recover() {
        val refusal = AtomicReference<String>()
        checkpoints.beforeRecoveryStep(RecoveryStep.DELETE_PENDING)
        val batch =
            synchronized(lock) {
                recovering.addAll(pending)
                pending.toList().also { pending.clear() }
            }
        try {
            // The first failure cancels the other keys in flight and is thrown.
            severalAtATime(batch) { key ->
                try {
                    deletePending(key)?.let(refusal::set)
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    // Not ours: rethrown as it is, it would only end this worker, and its keys would be lost.
                    throw L2StoreException(cancelled.javaClass.simpleName, unavailable = false)
                }
                synchronized(lock) {
                    announcing.remove(key)
                    forgetUntrackedLocked(key)
                }
            }
        } catch (failure: Throwable) {
            synchronized(lock) {
                apartToPendingLocked()
                // A notice-only one that does not fit loses its notice, and counts nothing.
                recovering.forEach { if (!addLocked(it) && !noticeOnly.remove(it)) untrackedLocked(it) }
                recovering.clear()
                // Back only to publish their notices: one that does not fit loses its notice, and counts nothing.
                announcing.forEach { if (!addLocked(it, unsent = false)) noticeOnly.remove(it) }
                announcing.clear()
            }
            throw failure
        }
        checkpoints.beforeRecoveryStep(RecoveryStep.BUMP_MARKS)
        val all = caches()
        all.forEach { it.changeAllMarks() }
        checkpoints.beforeRecoveryStep(RecoveryStep.CLEAR_MEMORY)
        all.forEach { it.clearAfterOutage() }
        checkpoints.beforeRecoveryStep(RecoveryStep.SWITCH)
        // The caches are asked outside the lock; again if one of a new cache was noted meanwhile.
        while (true) {
            if (switchToNormal(caches().associate { it.name to it.ttl }, refusal.get())) break
        }
        clearAfterSwitch()
    }

    /** Runs [action] on each of [keys], at most [OutageLimits.KEYS_IN_FLIGHT] at a time. */
    private suspend fun severalAtATime(
        keys: List<Pending>,
        action: suspend (Pending) -> Unit,
    ) {
        val next = AtomicInteger()
        coroutineScope {
            repeat(minOf(keys.size, OutageLimits.KEYS_IN_FLIGHT)) {
                launch {
                    while (true) action(keys.getOrNull(next.getAndIncrement()) ?: break)
                }
            }
        }
    }

    /**
     * Step 3: the pending keys become leftover and the mode changes. `false`, changing nothing, if [ttls] lacks the cache
     * of one of them.
     */
    private fun switchToNormal(
        ttls: Map<String, Duration>,
        refusal: String?,
    ): Boolean =
        synchronized(lock) {
            if (pending.any { it.cache !in ttls }) return false
            val now = ticker.read()
            val number = ++refusals
            for (key in pending) {
                // One refused by this recovery and changed again is leftover too.
                undeleted.remove(key)
                leftover[key] = Undeleted(now + ttls.getValue(key.cache).inWholeNanoseconds, number)
            }
            pending.clear()
            down = false
            overflowLogged = false
            logger.log(System.Logger.Level.INFO, "Valkey answers again: the outage mode ended")
            if (!closing) events?.outageEnded()
            anyApart = anyKeyApartLocked()
            if (undeleted.isNotEmpty()) warnUndeletedLocked(refusal)
            if (anyApart) startRetryingLocked()
            true
        }

    /**
     * Empties the memories once more, in normal mode. A failure is only logged: thrown to the probe loop, it would run the
     * recovery again, beside the loop of a new outage if there is one.
     */
    private fun clearAfterSwitch() {
        try {
            caches().forEach { it.clearStoredDuringOutage() }
        } catch (failure: Throwable) {
            warnRefused("Emptying the memory after the outage", failure.javaClass.simpleName)
        }
    }

    /**
     * Step 1 for one key: `DEL` in L2, then its notice. Only a Valkey that does not answer stops the recovery. Returns
     * the class name of a refused `DEL`, whose key is then undeleted.
     */
    private suspend fun deletePending(key: Pending): String? {
        var refusal: String? = null
        try {
            l2.delete(l2Key(keyPrefix, key.cache, key.encoded))
        } catch (failure: L2StoreException) {
            if (failure.unavailable) throw failure
            refusal = failure.reason
        }
        val refused = refusal
        if (refused != null) {
            keepUndeleted(key, refused)
        } else {
            synchronized(lock) {
                settleLocked(key)
                // Also a key that is in neither set, which the recovery took from the pending ones.
                deletedLocked(key)
                answeredLocked(key)
            }
        }
        if (bus == null) return refusal
        try {
            bus.publish(notice(key.cache, key.encoded))
        } catch (failure: L2StoreException) {
            if (failure.unavailable) throw failure
            warnRefused("Publishing the notice of a key changed during the outage", failure.reason)
        }
        return refusal
    }

    private fun cacheOf(key: Pending): ManagedCache? = caches().firstOrNull { it.name == key.cache }

    /**
     * A change whose `DEL` or `SET` Valkey refused with [reason]: in outage mode the key is pending; otherwise it is
     * undeleted and retried. Once closing, it is only kept, for the warning of [close]; after that warning was decided,
     * it logs its own line, if no line of a change was logged yet.
     */
    private fun keepRefusedChange(
        key: Pending,
        reason: String,
    ) {
        // Outside the lock, as every call to the caches.
        val ttl = cacheOf(key)?.ttl
        synchronized(lock) {
            // Before [addLocked], so that it does not log this change as one that was not sent.
            if (closed && !warned) {
                warned = true
                logger.log(
                    System.Logger.Level.WARNING,
                    "A change made after close() was refused by Valkey ($reason), which can keep the old value until ttl",
                )
            }
            if (down) {
                val added = addLocked(key)
                refusedLocked(key, reason, tracked = added || key in recovering)
                return
            }
            val none = undeleted.isEmpty()
            val tracked = ttl != null && keepUndeletedLocked(key, ttl)
            refusedLocked(key, reason, tracked)
            if (!tracked || closing) return
            if (none) warnUndeletedLocked(reason)
            startRetryingLocked()
        }
    }

    /** [keepUndeletedLocked] for a `DEL` that the recovery got refused. */
    private fun keepUndeleted(
        key: Pending,
        reason: String,
    ) {
        // Without its cache nothing of this instance can read the key, and there is no ttl to end its retries.
        val ttl = cacheOf(key)?.ttl
        synchronized(lock) {
            refusedLocked(key, reason, tracked = ttl != null && keepUndeletedLocked(key, ttl))
            answeredLocked(key)
        }
    }

    private fun answeredLocked(key: Pending) {
        recovering.remove(key)
        announcing.add(key)
    }

    /**
     * Keeps [key] as undeleted until [ttl] passes; `false` if the limit does not let it. One already there gets a new
     * deadline and refusal number: the instance changed it again, and another one may have stored a value in between. The
     * limit never rejects such a renewal.
     */
    private fun keepUndeletedLocked(
        key: Pending,
        ttl: Duration,
    ): Boolean {
        if (fullLocked(key)) return false
        leftover.remove(key)
        undeleted[key] = Undeleted(ticker.read() + ttl.inWholeNanoseconds, ++refusals)
        anyApart = true
        return true
    }

    private fun warnUndeletedLocked(reason: String?) {
        logger.log(
            System.Logger.Level.WARNING,
            "Valkey refused to delete or replace ${undeleted.size} changed keys ($reason): they are not read from it, " +
                "and deleting them is tried again every ${OutageLimits.PROBE_INTERVAL.inWholeSeconds} s until their ttl " +
                "passes; later refusals are not logged one by one while any of them is left",
        )
    }

    private fun startRetryingLocked() {
        if (retrying != null) return
        val outage = outages
        retrying = scope.launch(RecoveryTraffic) { retryUndeleted(outage) }
    }

    /**
     * First the leftover keys, at once and several at a time. Then rounds over what is left, one `DEL` at a time, until
     * nothing is or another outage begins. Like the probe, it survives any failure, and logs it once per class name.
     */
    private suspend fun retryUndeleted(outage: Long) {
        val logged = ConcurrentHashMap.newKeySet<String>()
        val first =
            synchronized(lock) {
                if (outages != outage) return
                leftover.keys.toList()
            }
        severalAtATime(first) { retrySafely(it, outage, logged) }
        while (true) {
            synchronized(lock) {
                if (outages != outage) return
                if (!anyKeyApartLocked()) {
                    retrying = null
                    return
                }
            }
            delay(OutageLimits.PROBE_INTERVAL)
            val round =
                synchronized(lock) {
                    if (outages != outage) return
                    expireLocked()
                    // A leftover key is still here only if its deletion failed for another cause.
                    undeleted.keys + leftover.keys
                }
            for (key in round) retrySafely(key, outage, logged)
        }
    }

    private suspend fun retrySafely(
        key: Pending,
        outage: Long,
        logged: MutableSet<String>,
    ) {
        try {
            retryDelete(key, outage)
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            reportRetryFailure(cancelled, logged)
        } catch (failure: Throwable) {
            reportRetryFailure(failure, logged)
        }
    }

    private fun expireLocked() {
        val now = ticker.read()
        // The leftover keys expire without a line.
        removeExpiredLocked(leftover, now)
        val before = undeleted.size
        removeExpiredLocked(undeleted, now)
        val expired = before - undeleted.size
        anyApart = down || anyKeyApartLocked()
        rearmOverflowLocked()
        if (expired == 0) return
        logger.log(
            System.Logger.Level.WARNING,
            "The ttl of $expired keys passed and Valkey never accepted to delete them: they are not retried",
        )
    }

    private fun removeExpiredLocked(
        keys: LinkedHashMap<Pending, Undeleted>,
        now: Long,
    ) {
        keys.entries.removeIf { (key, entry) ->
            val expired = entry.deadline - now <= 0
            if (expired) {
                expiredLocked(key)
                // It is still in [keys] here, so [forgetUntrackedLocked] would not see it leave.
                if (key !in pending && key !in recovering && key !in announcing) noticeOnly.remove(key)
            }
            expired
        }
    }

    /**
     * A change of [key] that Valkey refused with [reason]. [tracked]: the key is pending, being recovered with its `DEL`
     * not answered, leftover or undeleted. A key already reported counts nothing while it is tracked. The reason goes to
     * [events] in the same step as what the refusal counts.
     */
    private fun refusedLocked(
        key: Pending,
        reason: String,
        tracked: Boolean,
    ) {
        noticeOnly.remove(key)
        when {
            tracked && reported.add(key) -> countLocked(key.cache, waitingChange = 1, refused = 1, reason = reason)
            tracked -> reasonLocked(key, reason)
            key in reported -> untrackedLocked(key, reason)
            else -> countLocked(key.cache, refused = 1, untracked = 1, reason = reason)
        }
    }

    /** The reason of a refusal that counts nothing, for the next event of the cache. */
    private fun reasonLocked(
        key: Pending,
        reason: String,
    ) {
        if (!closed) events?.refusalReason(key.cache, reason)
    }

    /** Valkey accepted to delete or replace [key]. */
    private fun deletedLocked(key: Pending) {
        if (reported.remove(key)) countLocked(key.cache, waitingChange = -1, deleted = 1)
    }

    /** The ttl of [key] passed. */
    private fun expiredLocked(key: Pending) {
        if (reported.remove(key)) countLocked(key.cache, waitingChange = -1, expired = 1)
    }

    /** A change of [key] that nobody will send to Valkey any more. */
    private fun untrackedLocked(
        key: Pending,
        reason: String? = null,
    ) {
        countLocked(key.cache, waitingChange = if (reported.remove(key)) -1 else 0, untracked = 1, reason = reason)
    }

    private fun countLocked(
        cache: String,
        waitingChange: Int = 0,
        refused: Long = 0,
        deleted: Long = 0,
        expired: Long = 0,
        untracked: Long = 0,
        reason: String? = null,
    ) {
        if (closed) return
        val now = (waiting[cache] ?: 0) + waitingChange
        waiting[cache] = now
        events?.refusedChanges(cache, refused, deleted, expired, untracked, now, reason)
        if (refused > 0 || untracked > 0) lines.add(cache, refused, untracked)
    }

    /**
     * One `DEL` of a leftover or undeleted key: once accepted, the key leaves its set, is dropped here and then its
     * notice goes out. A key refused again after this `DEL` was given stays in the set, but is dropped and announced too:
     * the `DEL` was applied. No `DEL` is started once the ttl of the key has passed; [expireLocked] removes it in the next
     * round. A `DEL` started before, and queued behind an uncompleted write of its key, may still be sent after the ttl:
     * at most, it deletes a newer value, and the next read asks the source.
     */
    private suspend fun retryDelete(
        key: Pending,
        outage: Long,
    ) {
        val number =
            synchronized(lock) {
                val entry = if (outages == outage) undeleted[key] ?: leftover[key] else null
                entry?.takeIf { it.deadline - ticker.read() > 0 }?.refusal
            } ?: return
        try {
            l2.delete(l2Key(keyPrefix, key.cache, key.encoded))
        } catch (failure: L2StoreException) {
            if (failure.unavailable) {
                currentCoroutineContext().ensureActive()
                // This `DEL` again is not a new change of the key.
                recordFailure(key.cache, key.encoded, failure.reason, newChange = false)
            } else {
                keepRefusedLeftover(key, number, failure.reason)
            }
            return
        }
        synchronized(lock) { settleLocked(key, number) }
        cacheOf(key)?.dropKey(key.encoded)
        if (bus != null) publishAfterRetry(bus, key)
    }

    /**
     * The leftover key [key], still with [number], becomes undeleted after a `DEL` refused with [reason]. It keeps the
     * number: a change ordered after it became leftover, which waits for that `DEL`, still takes it out.
     */
    private fun keepRefusedLeftover(
        key: Pending,
        number: Long,
        reason: String,
    ) {
        val ttl = cacheOf(key)?.ttl
        synchronized(lock) {
            noticeOnly.remove(key)
            if (leftover[key]?.refusal != number) {
                reasonLocked(key, reason)
                return
            }
            refusedLocked(key, reason, tracked = true)
            if (ttl == null) return
            val none = undeleted.isEmpty()
            leftover.remove(key)
            undeleted[key] = Undeleted(ticker.read() + ttl.inWholeNanoseconds, number)
            if (none) warnUndeletedLocked(reason)
        }
    }

    /**
     * Not cancellable, as the notices of the operations: the key may have left [undeleted], so if another outage cancels
     * the retry loop, only this can leave it pending.
     */
    private suspend fun publishAfterRetry(
        bus: InvalidationBus,
        key: Pending,
    ) {
        withContext(NonCancellable) {
            try {
                val message = notice(key.cache, key.encoded)
                deliverNotice(key.cache, key.encoded) { bus.publish(message) }
            } catch (failure: L2StoreException) {
                // Only a refusal gets here: [deliverNotice] keeps as pending a key whose notice got no answer.
                warnRefused("Publishing the notice of a key deleted by a retry", failure.reason)
            }
        }
    }

    private fun reportRetryFailure(
        failure: Throwable,
        logged: MutableSet<String>,
    ) {
        val reason = failure.javaClass.simpleName
        if (logged.add(reason)) warnRefused("Retrying to delete a key from Valkey", reason)
    }

    private fun warnRefused(
        what: String,
        reason: String,
    ) {
        logger.log(System.Logger.Level.WARNING, "$what failed: $reason")
    }
}
