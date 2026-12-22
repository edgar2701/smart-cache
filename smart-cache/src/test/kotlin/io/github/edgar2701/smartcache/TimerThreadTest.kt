// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/** `close()` stops the `smart-cache-timer` thread of that `SmartCaches`, found by identity and not only by name. */
class TimerThreadTest {
    private fun SmartCaches.runOneLoad() {
        val texts = cache<String, String>("texts", source = { "v" }) { ttl = 1.minutes }
        runBlocking { texts.get("k") }
    }

    @Test
    fun `close stops the timer thread of a local SmartCaches after a load`() {
        val caches = SmartCaches.local()
        caches.runOneLoad()

        val thread = caches.timerThread()
        assertNotNull(thread, "a load that ran the source started the timer")
        // While a coroutine runs on it, kotlinx appends " @coroutine#n" to the name (debug mode under -ea).
        assertTrue(thread!!.name.startsWith("smart-cache-timer"), thread.name)
        assertTrue(thread.isAlive)
        assertTrue(Thread.getAllStackTraces().keys.any { it === thread }, "the thread is in the JVM")

        caches.close()
        thread.join(10_000)

        assertFalse(thread.isAlive, "close() stopped the timer thread")
    }

    @Test
    fun `closing one SmartCaches does not stop the timer thread of another`() {
        val first = SmartCaches.local()
        val second = SmartCaches.local()
        first.runOneLoad()
        second.runOneLoad()
        val firstThread = first.timerThread()!!
        val secondThread = second.timerThread()!!
        assertNotSame(firstThread, secondThread)

        first.close()
        firstThread.join(10_000)

        assertFalse(firstThread.isAlive)
        assertTrue(secondThread.isAlive, "the other instance keeps its own thread")
        second.close()
        secondThread.join(10_000)
        assertFalse(secondThread.isAlive)
    }
}
