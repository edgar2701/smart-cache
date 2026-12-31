// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.OutageEndedEvent
import io.github.edgar2701.smartcache.OutageStartedEvent
import io.github.edgar2701.smartcache.RefusedChangesEvent
import io.github.edgar2701.smartcache.SmartCacheListener
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Takes the events of one instance to its [listener], on [dispatcher], one call at a time.
 *
 * It keeps states and counts and not a queue, so its memory is bounded. Of the outage: the current state (up, or down
 * with its event) and whether the last one the listener received was down. After each call it looks again, and calls only
 * if the two differ. Of the refused changes: one entry per cache, where what was not told yet adds up. After an event of a
 * cache is handed over, that cache rests for [REST], timed on [timerDispatcher]; `close()` ignores the rest. A call that
 * threw counts as received.
 *
 * [outageStarted], [outageEnded], [refusalReason] and [refusedChanges] neither block nor throw: [OutageMode] calls them
 * with its lock held. The listener is never called with a lock held.
 */
internal class EventDelivery(
    private val listener: SmartCacheListener,
    private val dispatcher: CoroutineDispatcher,
    private val logger: System.Logger,
    timerDispatcher: CoroutineDispatcher = dispatcher,
) {
    /** What the listener was not told yet about the refused changes of one cache. */
    private class Tally {
        var refused = 0L
        var deleted = 0L
        var expired = 0L
        var untracked = 0L

        /** As of the last count. */
        var waiting = 0
        var reason: String? = null
        var resting = false

        val isEmpty: Boolean get() = refused == 0L && deleted == 0L && expired == 0L && untracked == 0L

        fun take(cacheName: String): RefusedChangesEvent {
            val event = RefusedChangesEvent(cacheName, refused, deleted, expired, untracked, waiting, reason)
            refused = 0
            deleted = 0
            expired = 0
            untracked = 0
            reason = null
            return event
        }
    }

    private val lock = ReentrantLock()

    /** Signalled when a call returns, and when there is nothing left to deliver. */
    private val progress = lock.newCondition()

    /** The event of the outage under way, or `null` while up; guarded by [lock], as the fields below. */
    private var current: OutageStartedEvent? = null
    private var receivedDown = false

    /** By the name of the cache, in the order in which they get their turn. */
    private val tallies = LinkedHashMap<String, Tally>()

    /** Whether a delivery is on its way to [dispatcher] or running. */
    private var scheduled = false

    /** The thread inside the listener, if any. */
    private var caller: Thread? = null

    /** Set when [close] starts: no cache rests any more. */
    private var closing = false
    private var closed = false

    private val timers = CoroutineScope(SupervisorJob() + timerDispatcher)

    /** The class names already logged, of what the listener threw and of what [dispatcher] threw. */
    private val failures = ConcurrentHashMap.newKeySet<String>()
    private val dispatchFailures = ConcurrentHashMap.newKeySet<String>()

    fun outageStarted(
        atStartup: Boolean,
        reason: String,
    ) {
        changed(OutageStartedEvent(atStartup, reason))
    }

    fun outageEnded() {
        changed(null)
    }

    /**
     * The class name of a refusal of a change of [cache] that counts nothing, for its next event. It does not cause one by
     * itself.
     */
    fun refusalReason(
        cache: String,
        reason: String,
    ) {
        lock.withLock {
            if (!closed) tallies.getOrPut(cache, ::Tally).reason = reason
        }
    }

    /**
     * Adds to what the next event of [cache] counts; [waiting] is the state after it. [reason], if what is counted is a
     * refusal, is set in the same step, so that no event takes one without the other.
     */
    fun refusedChanges(
        cache: String,
        refused: Long = 0,
        deleted: Long = 0,
        expired: Long = 0,
        untracked: Long = 0,
        waiting: Int,
        reason: String? = null,
    ) {
        lock.withLock {
            if (closed) return
            val tally = tallies.getOrPut(cache, ::Tally)
            tally.refused += refused
            tally.deleted += deleted
            tally.expired += expired
            tally.untracked += untracked
            tally.waiting = waiting
            if (reason != null) tally.reason = reason
        }
        schedule()
    }

    /**
     * Waits, blocking this thread at most [wait] of real time, for the listener to take what is left, without the rest of
     * any cache, and then discards it: no call starts after this returns, and one already running is not interrupted. It
     * does not wait when the listener itself calls it. An interrupt does not cut the wait short: the thread keeps its
     * interrupt flag when this returns. Calling it again has no effect.
     */
    fun close(wait: Duration) {
        var waits = false
        var held = false
        lock.withLock {
            if (closed) return
            closing = true
            waits = caller !== Thread.currentThread() && wait > Duration.ZERO
            // What a rest held back has no delivery on its way. An outage event that the dispatcher refused is not retried.
            held = waits && readyLocked() != null
        }
        if (held) schedule()
        var interrupted = false
        lock.withLock {
            if (waits) {
                val start = System.nanoTime()
                while (busyLocked()) {
                    val left = wait.inWholeNanoseconds - (System.nanoTime() - start)
                    if (left <= 0) break
                    try {
                        progress.await(left, TimeUnit.NANOSECONDS)
                    } catch (_: InterruptedException) {
                        // The wait goes on, within the same bound; the flag is restored at the end.
                        interrupted = true
                    }
                }
            }
            closed = true
        }
        timers.cancel()
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun busyLocked(): Boolean = caller != null || (scheduled && dueLocked())

    private fun differsLocked(): Boolean = (current != null) != receivedDown

    /** The name of the first cache that has something to say and is not resting, or `null`. */
    private fun readyLocked(): String? = tallies.entries.firstOrNull { !it.value.isEmpty && (closing || !it.value.resting) }?.key

    private fun dueLocked(): Boolean = differsLocked() || readyLocked() != null

    private fun changed(state: OutageStartedEvent?) {
        lock.withLock {
            if (closed) return
            current = state
        }
        schedule()
    }

    private fun schedule() {
        lock.withLock {
            if (closed || scheduled || !dueLocked()) return
            scheduled = true
        }
        try {
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { deliver() })
        } catch (failure: Throwable) {
            // For example, no thread can be created. The next change tries again; if the outage ends before another
            // try, neither its start nor its end is reported (the log has both).
            lock.withLock {
                scheduled = false
                progress.signalAll()
            }
            // Once per class: a dispatcher that keeps throwing is tried on every change.
            val name = failure.javaClass.name
            if (dispatchFailures.add(name)) warn("Passing an event to the listener failed: $name")
        }
    }

    private fun deliver() {
        while (true) {
            var started: OutageStartedEvent? = null
            var refused: RefusedChangesEvent? = null
            var rest: Tally? = null
            lock.withLock {
                // A call under way looks again when it returns.
                if (caller != null) return
                if (closed || !dueLocked()) {
                    scheduled = false
                    progress.signalAll()
                    return
                }
                if (differsLocked()) {
                    started = current
                    receivedDown = started != null
                } else {
                    val cache = checkNotNull(readyLocked())
                    // To the end of the line, so that one cache does not keep the others waiting.
                    val tally = checkNotNull(tallies.remove(cache))
                    tallies[cache] = tally
                    refused = tally.take(cache)
                    tally.resting = true
                    rest = tally
                }
                caller = Thread.currentThread()
            }
            try {
                rest?.let(::startRest)
                call(started, refused)
            } finally {
                lock.withLock {
                    caller = null
                    progress.signalAll()
                }
            }
        }
    }

    private fun startRest(tally: Tally) {
        try {
            timers.launch {
                delay(REST)
                lock.withLock { tally.resting = false }
                schedule()
            }
        } catch (_: Throwable) {
            // No rest, then: a count is never kept waiting for a timer that will not come.
            lock.withLock { tally.resting = false }
        }
    }

    private fun call(
        started: OutageStartedEvent?,
        refused: RefusedChangesEvent?,
    ) {
        try {
            when {
                refused != null -> listener.onRefusedChanges(refused)
                started != null -> listener.onOutageStarted(started)
                else -> listener.onOutageEnded(OutageEndedEvent())
            }
        } catch (failure: Throwable) {
            // Never its message or its stack trace: they can hold a key or a value.
            val name = failure.javaClass.name
            if (failures.add(name)) warn("The listener failed with $name; the next events are still passed to it")
        } finally {
            // An interrupt that the listener leaves set is not for the next call.
            Thread.interrupted()
        }
    }

    private fun warn(message: String) {
        try {
            logger.log(System.Logger.Level.WARNING, message)
        } catch (_: Throwable) {
            // A logger that fails must not stop the delivery, and there is nowhere else to say it.
        }
    }

    private companion object {
        /** The least time between two events of the refused changes of one cache. */
        val REST = 1.seconds
    }
}
