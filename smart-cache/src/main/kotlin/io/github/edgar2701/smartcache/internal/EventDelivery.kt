// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.OutageEndedEvent
import io.github.edgar2701.smartcache.OutageStartedEvent
import io.github.edgar2701.smartcache.SmartCacheListener
import kotlinx.coroutines.CoroutineDispatcher
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration

/**
 * Takes the events of one instance to its [listener], on [dispatcher], one call at a time.
 *
 * It keeps states and not a queue, so its memory is bounded: the current one (up, or down with its event) and whether the
 * last one the listener received was down. After each call it looks again, and calls only if the two differ. A call that
 * threw counts as received.
 *
 * [outageStarted] and [outageEnded] neither block nor throw: [OutageMode] calls them with its lock held. The listener is
 * never called with a lock held.
 */
internal class EventDelivery(
    private val listener: SmartCacheListener,
    private val dispatcher: CoroutineDispatcher,
    private val logger: System.Logger,
) {
    private val lock = ReentrantLock()

    /** Signalled when a call returns, and when there is nothing left to deliver. */
    private val progress = lock.newCondition()

    /** The event of the outage under way, or `null` while up; guarded by [lock], as the fields below. */
    private var current: OutageStartedEvent? = null
    private var receivedDown = false

    /** Whether a delivery is on its way to [dispatcher] or running. */
    private var scheduled = false

    /** The thread inside the listener, if any. */
    private var caller: Thread? = null
    private var closed = false

    private val failures = ConcurrentHashMap.newKeySet<String>()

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
     * Waits, blocking this thread at most [wait] of real time, for the listener to take what is left, and then discards
     * the rest: no call starts after this returns, and one already running is not interrupted. It does not wait when the
     * listener itself calls it. An interrupt does not cut the wait short: the thread keeps its interrupt flag when this
     * returns. Calling it again has no effect.
     */
    fun close(wait: Duration) {
        var interrupted = false
        lock.withLock {
            if (closed) return
            if (caller !== Thread.currentThread()) {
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
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun busyLocked(): Boolean = caller != null || (scheduled && differsLocked())

    private fun differsLocked(): Boolean = (current != null) != receivedDown

    private fun changed(state: OutageStartedEvent?) {
        lock.withLock {
            if (closed) return
            current = state
            if (scheduled || !differsLocked()) return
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
            warn("Passing an event to the listener failed: ${nameOf(failure)}")
        }
    }

    private fun deliver() {
        while (true) {
            var started: OutageStartedEvent? = null
            lock.withLock {
                // A call under way looks again when it returns.
                if (caller != null) return
                if (closed || !differsLocked()) {
                    scheduled = false
                    progress.signalAll()
                    return
                }
                started = current
                receivedDown = started != null
                caller = Thread.currentThread()
            }
            try {
                call(started)
            } finally {
                lock.withLock {
                    caller = null
                    progress.signalAll()
                }
            }
        }
    }

    private fun call(started: OutageStartedEvent?) {
        try {
            if (started != null) listener.onOutageStarted(started) else listener.onOutageEnded(OutageEndedEvent())
        } catch (failure: Throwable) {
            // Never its message or its stack trace: they can hold a key or a value.
            val name = nameOf(failure)
            if (failures.add(name)) warn("The listener failed with $name; the next events are still passed to it")
        } finally {
            // An interrupt that the listener leaves set is not for the next call.
            Thread.interrupted()
        }
    }

    private fun nameOf(failure: Throwable): String = failure.javaClass.simpleName.ifEmpty { failure.javaClass.name }

    private fun warn(message: String) {
        try {
            logger.log(System.Logger.Level.WARNING, message)
        } catch (_: Throwable) {
            // A logger that fails must not stop the delivery, and there is nowhere else to say it.
        }
    }
}
