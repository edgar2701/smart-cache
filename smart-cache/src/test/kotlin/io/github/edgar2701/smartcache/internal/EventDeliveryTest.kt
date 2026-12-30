// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.CapturingLogger
import io.github.edgar2701.smartcache.ENDED
import io.github.edgar2701.smartcache.OutageEndedEvent
import io.github.edgar2701.smartcache.OutageStartedEvent
import io.github.edgar2701.smartcache.RecordingListener
import io.github.edgar2701.smartcache.SmartCacheListener
import io.github.edgar2701.smartcache.startedCall
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** What `SmartCaches` cannot reach: [EventDelivery] closed with a dispatcher that has not run, or told after it. */
@Timeout(60)
class EventDeliveryTest {
    private val listener = RecordingListener()

    private fun TestScope.delivery() = EventDelivery(listener, StandardTestDispatcher(testScheduler), CapturingLogger())

    @Test
    fun `it passes on the start with its data and the end`() =
        runTest {
            val delivery = delivery()

            delivery.outageStarted(true, "ConnectionException")
            runCurrent()
            delivery.outageEnded()
            runCurrent()

            assertEquals(listOf(startedCall("ConnectionException", atStartup = true), ENDED), listener.calls)
            delivery.close(1.seconds)
        }

    @Test
    fun `an event that could not be taken within the wait is discarded for good`() =
        runTest {
            val delivery = delivery()
            delivery.outageStarted(false, "TimeoutException")

            // The dispatcher cannot run while this thread is in close(): to it, the listener is busy.
            delivery.close(100.milliseconds)
            runCurrent()

            assertEquals(emptyList<String>(), listener.calls)
        }

    @Test
    fun `nothing is delivered of what happens after close, and closing again does not wait`() =
        runTest {
            val delivery = delivery()
            delivery.close(60.seconds)

            delivery.outageStarted(false, "TimeoutException")
            runCurrent()
            delivery.outageEnded()
            runCurrent()
            val took = measureTime { delivery.close(60.seconds) }

            assertEquals(emptyList<String>(), listener.calls)
            assertTrue(took < 20.seconds, "$took")
        }

    private object First {
        class Boom : RuntimeException("SECRET-FIRST")
    }

    private object Second {
        class Boom : RuntimeException("SECRET-SECOND")
    }

    @Test
    fun `two classes with one simple name have each their line, with the full class name`() =
        runTest {
            val logger = CapturingLogger()
            val throwing = RecordingListener(started = { throw First.Boom() }, ended = { throw Second.Boom() })
            val delivery = EventDelivery(throwing, StandardTestDispatcher(testScheduler), logger)

            repeat(2) {
                delivery.outageStarted(false, "TimeoutException")
                runCurrent()
                delivery.outageEnded()
                runCurrent()
            }

            assertEquals(4, throwing.calls.size)
            for (name in listOf(First.Boom::class.java.name, Second.Boom::class.java.name)) {
                assertEquals(1, logger.messages.count { name in it }, "one line for $name: ${logger.text()}")
            }
            assertEquals(2, logger.messages.size, logger.text())
            assertFalse("SECRET" in logger.text(), logger.text())
            delivery.close(1.seconds)
        }

    /** A dispatcher of one's own: [run] takes each delivery. */
    private fun dispatcher(run: (Runnable) -> Unit) =
        object : CoroutineDispatcher() {
            override fun dispatch(
                context: CoroutineContext,
                block: Runnable,
            ) = run(block)
        }

    @Test
    fun `close by an interrupted thread still waits for the event to be delivered, and keeps the flag`() {
        val pending = AtomicReference<Runnable>()
        val delivery = EventDelivery(listener, dispatcher(pending::set), CapturingLogger())
        delivery.outageStarted(false, "TimeoutException")
        val stillInterrupted = AtomicBoolean()
        val closer =
            thread(start = false, isDaemon = true) {
                Thread.currentThread().interrupt()
                delivery.close(60.seconds)
                stillInterrupted.set(Thread.currentThread().isInterrupted)
            }
        closer.start()

        // Nothing tells that close() is waiting but the state of its thread; it ends here if close() gives up.
        val start = System.nanoTime()
        while (closer.state != Thread.State.TIMED_WAITING && closer.state != Thread.State.TERMINATED) {
            check(System.nanoTime() - start < 30.seconds.inWholeNanoseconds) { "close() neither waits nor returns" }
            Thread.onSpinWait()
        }
        pending.get().run()
        closer.join(20_000)

        assertFalse(closer.isAlive, "close() did not return once the event was delivered")
        assertEquals(listOf(startedCall("TimeoutException")), listener.calls)
        assertTrue(stillInterrupted.get(), "the interrupt flag was lost")
    }

    @Test
    fun `an interrupt that the listener leaves set is not seen by the next call`() {
        lateinit var delivery: EventDelivery
        val interruptedAtEnd = mutableListOf<Boolean>()
        val interrupting =
            object : SmartCacheListener {
                override fun onOutageStarted(event: OutageStartedEvent) {
                    // The end is passed by the same delivery, on this thread: no executor clears the flag between them.
                    delivery.outageEnded()
                    Thread.currentThread().interrupt()
                }

                override fun onOutageEnded(event: OutageEndedEvent) {
                    interruptedAtEnd += Thread.currentThread().isInterrupted
                }
            }
        delivery = EventDelivery(interrupting, dispatcher { it.run() }, CapturingLogger())

        try {
            delivery.outageStarted(false, "TimeoutException")

            assertEquals(listOf(false), interruptedAtEnd)
        } finally {
            Thread.interrupted()
        }
    }
}
