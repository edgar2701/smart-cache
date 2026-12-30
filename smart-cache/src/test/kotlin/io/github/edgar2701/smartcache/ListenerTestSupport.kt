// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import org.junit.jupiter.api.Assertions.assertTrue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit.SECONDS

/** What [RecordingListener] notes for the end of an outage. */
internal const val ENDED = "ended"

/** What [RecordingListener] notes for the start of an outage. */
internal fun startedCall(
    reason: String,
    atStartup: Boolean = false,
): String = "started atStartup=$atStartup reason=$reason"

/**
 * A listener that keeps its calls in order; [started], [ended] and [refusedChanges] run inside the call, after it was
 * noted. [await] counts a call once they have returned or thrown, so what they wrote can be read after it.
 *
 * The events of the refused changes are apart: they are in [changes], not in [calls], and [awaitChanges] counts them.
 */
internal class RecordingListener(
    private val started: (OutageStartedEvent) -> Unit = {},
    private val ended: () -> Unit = {},
    private val refusedChanges: (RefusedChangesEvent) -> Unit = {},
) : SmartCacheListener {
    val calls = CopyOnWriteArrayList<String>()
    private val arrived = Semaphore(0)

    /** The events of the refused changes, in order. */
    val changes = CopyOnWriteArrayList<Changes>()
    private val changesArrived = Semaphore(0)

    override fun onRefusedChanges(event: RefusedChangesEvent) {
        changes += Changes(event)
        try {
            refusedChanges(event)
        } finally {
            changesArrived.release()
        }
    }

    /** As [await], for [changes]. */
    fun awaitChanges(count: Int = 1) {
        assertTrue(changesArrived.tryAcquire(count, 30, SECONDS), "the listener did not finish the call; it got $changes")
    }

    override fun onOutageStarted(event: OutageStartedEvent) {
        calls += startedCall(event.reason, event.atStartup)
        try {
            started(event)
        } finally {
            arrived.release()
        }
    }

    override fun onOutageEnded(event: OutageEndedEvent) {
        calls += ENDED
        try {
            ended()
        } finally {
            arrived.release()
        }
    }

    /** Waits, at most 30 s, for [count] more calls to finish than already awaited. For a listener on a real thread. */
    fun await(count: Int = 1) {
        assertTrue(arrived.tryAcquire(count, 30, SECONDS), "the listener did not finish the call; it got $calls")
    }
}

/** Holds the thread of a listener inside its call until [release]. */
internal class Block {
    private val entered = CountDownLatch(1)
    private val released = CountDownLatch(1)

    @Volatile var interrupted = false
        private set

    @Volatile var returned = false
        private set

    /** For the listener. */
    fun hold() {
        entered.countDown()
        try {
            released.await(30, SECONDS)
            interrupted = Thread.currentThread().isInterrupted
        } catch (_: InterruptedException) {
            interrupted = true
        }
        returned = true
    }

    fun awaitEntered() {
        assertTrue(entered.await(30, SECONDS), "the listener was never called")
    }

    fun release() {
        released.countDown()
    }
}

/** Waits for the end of the events thread of [runtime]. */
internal fun assertEventsThreadEnds(thread: Thread) {
    thread.join(10_000)
    assertTrue(!thread.isAlive, "the events thread is still alive")
}

/** The events thread of this runtime, which must exist by now. */
internal fun CacheRuntime.requireEventsThread(): Thread = checkNotNull(eventsThread()) { "there is no events thread" }

/** The `smart-cache-events` threads alive now, of any runtime. */
internal fun eventThreads(): Set<Thread> =
    Thread
        .getAllStackTraces()
        .keys
        .filter { it.isAlive && it.name.startsWith("smart-cache-events") }
        .toSet()
