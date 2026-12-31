// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.SmartCacheListener
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executor
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What a [io.github.edgar2701.smartcache.SmartCaches] needs from its surroundings. Tests replace all of it:
 * the [ticker] and the [dispatcher] come from `runTest`'s scheduler, the [executor] of Caffeine runs inline so that
 * eviction is observable, and [checkpoints] let a test stop a load at each step of the algorithm.
 *
 * [logger] receives the warnings of the library; it never gets keys, values or passwords.
 *
 * [timerDispatcher] runs the `loadTimeout` deadlines and the second between the events of a cache. It must not be the
 * [dispatcher] of the loads: a source that blocks its thread can occupy every thread of that one, and the deadline that
 * releases its waiters would never run. When
 * it is not given, the runtime creates one daemon thread, shared by all the caches of the `SmartCaches`, and owns it
 * until [stopThreads].
 *
 * [eventDispatcher] runs the calls to [listener]. When it is not given and there is a listener, the runtime owns one more
 * daemon thread, `smart-cache-events`, created on the first event and stopped by [stopThreads].
 */
internal class CacheRuntime(
    val ticker: Ticker = Ticker.systemTicker(),
    val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    val executor: Executor = ForkJoinPool.commonPool(),
    val checkpoints: Checkpoints = Checkpoints.NONE,
    timerDispatcher: CoroutineDispatcher? = null,
    val logger: System.Logger = System.getLogger(LOGGER_NAME),
    /** The most that `close()` waits, in real time, to send what is under way to Valkey. */
    val closeWait: Duration = 5.seconds,
    listener: SmartCacheListener? = null,
    eventDispatcher: CoroutineDispatcher? = null,
    /** The most that `close()` waits, in real time, for the listener. */
    val listenerWait: Duration = 1.seconds,
) {
    private val timerThreadRef = AtomicReference<Thread?>()
    private val ownedTimer: ScheduledThreadPoolExecutor? = if (timerDispatcher == null) newTimerThread(timerThreadRef) else null

    val timerDispatcher: CoroutineDispatcher =
        timerDispatcher ?: ownedTimer!!.asCoroutineDispatcher()

    private val eventsThreadRef = AtomicReference<Thread?>()
    private val ownedEvents: ThreadPoolExecutor? =
        if (listener != null && eventDispatcher == null) newEventsThread(eventsThreadRef) else null

    /** `null` without a listener. */
    val events: EventDelivery? =
        listener?.let {
            EventDelivery(it, eventDispatcher ?: ownedEvents!!.asCoroutineDispatcher(), logger, timerDispatcher = this.timerDispatcher)
        }

    /** Tasks waiting in the owned timer's queue, cancelled ones included. Used by tests; 0 for an injected timer. */
    fun timerQueueSize(): Int = ownedTimer?.queue?.size ?: 0

    /** Test probe: the `smart-cache-timer` thread of this runtime, once it exists. */
    fun timerThread(): Thread? = timerThreadRef.get()

    /** Test probe: the `smart-cache-events` thread of this runtime, once it exists. */
    fun eventsThread(): Thread? = eventsThreadRef.get()

    /**
     * Stops the threads that this runtime created. Call it after the caches are closed, or when their creation failed.
     * Events not delivered yet are discarded without waiting; a call to the listener under way is not interrupted.
     */
    fun stopThreads() {
        events?.close(Duration.ZERO)
        ownedTimer?.shutdownNow()
        // Not shutdownNow(): it would interrupt the listener.
        ownedEvents?.shutdown()
    }

    internal companion object {
        const val LOGGER_NAME = "io.github.edgar2701.smartcache"

        /** One thread, not started until the first task. */
        fun newEventsThread(created: AtomicReference<Thread?>): ThreadPoolExecutor {
            // This thread runs application code: it takes the class loader of who creates the runtime, not the one of
            // whichever thread happens to detect the first outage.
            val loader = Thread.currentThread().contextClassLoader
            return ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue()) { task ->
                Thread(task, "smart-cache-events").apply {
                    isDaemon = true
                    contextClassLoader = loader
                    created.set(this)
                }
            }
        }

        fun newTimerThread(created: AtomicReference<Thread?>): ScheduledThreadPoolExecutor =
            ScheduledThreadPoolExecutor(1) { task ->
                Thread(task, "smart-cache-timer").apply {
                    isDaemon = true
                    created.set(this)
                }
            }.apply {
                // A load that finishes cancels its timer: the cancelled task must leave the queue at once and not stay
                // there, holding the flight, until its deadline. It has to be a ScheduledThreadPoolExecutor itself:
                // kotlinx.coroutines does not set this policy on the wrapper that `Executors` returns.
                removeOnCancelPolicy = true
                executeExistingDelayedTasksAfterShutdownPolicy = false
            }
    }
}

/** Test hooks at the steps of `get` and `invalidate`. All of them do nothing by default. */
internal class Checkpoints(
    /** In `get`, when it joins a load already in flight, before waiting for it. Not called by the `get` that starts it. */
    val afterJoin: (key: String) -> Unit = {},
    /** In the load, right after opening its mark. */
    val afterMark: suspend (key: String) -> Unit = {},
    /** In the load, right after the source returned a value. */
    val afterSource: suspend (key: String) -> Unit = {},
    /**
     * In `local`, in `storeInL1`, after the first mark check and before storing. In `remote` and `tiered`, after the
     * mark check of a load and before its SET in L2.
     */
    val beforeStore: suspend (key: String) -> Unit = {},
    /** In `remote` and `tiered`, in `storeInL1` (of a load or a `put`), after the first mark check and before the lock. */
    val beforeLocalStore: suspend (key: String) -> Unit = {},
    /**
     * In `local` and `tiered`, in `storeInL1`, after storing and after the lock of the mark is released. In `remote`,
     * which has no L1, after the SET of a load.
     */
    val afterStore: suspend (key: String) -> Unit = {},
    /**
     * In `storeInL1`, inside the lock of the mark, after the check and before the store. Not `suspend`: nothing may
     * suspend while the lock is held. A test blocks here with a latch to hold the lock from a real thread.
     */
    val insideStore: (key: String) -> Unit = {},
    /** In `invalidate`, before `drop`. A test can make it throw to simulate a failing invalidation. */
    val beforeInvalidate: suspend (key: String) -> Unit = {},
    /** In the load of `remote` and `tiered`, right after its SET in L2 returned (written or not), in both modes. */
    val afterL2Set: suspend (key: String) -> Unit = {},
    /**
     * In `put` and `invalidate` during an outage, after reading that the instance is down (without the lock) and before
     * noting the key as pending under the lock.
     */
    val beforeNotePending: suspend (key: String) -> Unit = {},
    /**
     * In `put` and `invalidate` of `remote` and `tiered`, and in `write`'s invalidation, when the order is over and its
     * outcome is about to be handed to the caller. Not `suspend`: a test cancels the caller here.
     */
    val afterOrder: (key: String) -> Unit = {},
    /**
     * In `write` of `remote` and `tiered`, when every key was invalidated and the outcome is about to be handed to the
     * caller. Not `suspend`: a test cancels the caller here.
     */
    val afterInvalidation: () -> Unit = {},
    /** In the recovery of the outage mode (§3.2), right before each step. */
    val beforeRecoveryStep: suspend (step: RecoveryStep) -> Unit = {},
) {
    companion object {
        val NONE = Checkpoints()
    }
}
