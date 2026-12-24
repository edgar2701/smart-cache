// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.minutes

/** Real threads: the lock that makes "check the mark and store" one step (PLAN §3, `local`). No time is involved. */
class LocalConcurrencyTest {
    @Test
    fun `a drop waits while a load checks the mark and stores, so the stale value cannot survive`() {
        val inside = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val caches =
            SmartCaches(
                CacheRuntime(
                    dispatcher = Dispatchers.Default,
                    executor = Executor { it.run() },
                    checkpoints =
                        Checkpoints(
                            insideStore = {
                                inside.countDown()
                                proceed.await(SAFETY_SECONDS, TimeUnit.SECONDS)
                            },
                        ),
                ),
            )
        val source = CountingSource()
        val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
        val invalidated = AtomicBoolean(false)
        try {
            var invalidator: Thread? = null
            val reader = thread { runBlocking { users.get(1) } }
            try {
                assertTrue(inside.await(SAFETY_SECONDS, TimeUnit.SECONDS), "the load reached the store")

                val thread =
                    thread {
                        runBlocking { users.invalidate(1) }
                        invalidated.set(true)
                    }
                invalidator = thread
                // Wait for the condition, not for time: the drop is either queued behind the load or it finished.
                // The deadline only keeps a broken test (e.g. a dead invalidator thread) from hanging.
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SAFETY_SECONDS)
                while (!caches.hasThreadWaitingForMark("users", "1") && !invalidated.get()) {
                    check(System.nanoTime() < deadline && thread.isAlive) { "the invalidator neither waited nor finished" }
                    Thread.onSpinWait()
                }

                assertTrue(caches.hasThreadWaitingForMark("users", "1"), "the drop waits for the load to finish storing")
                assertFalse(invalidated.get())
            } finally {
                proceed.countDown()
                reader.join()
                invalidator?.join()
            }

            runBlocking { users.get(1) }
            assertEquals(2, source.calls, "the invalidated value was not left in memory")
        } finally {
            caches.close()
        }
    }

    @Test
    fun `completed loads do not leave their cancelled timers in the timer queue`() {
        val runtime = CacheRuntime(dispatcher = Dispatchers.Default, executor = Executor { it.run() })
        val caches = SmartCaches(runtime)
        try {
            val users =
                caches.cache<Long, UserDto>("users", source = { UserDto(it.toString(), "n") }) {
                    ttl = 10.minutes
                    loadTimeout = 30.minutes
                }

            for (id in 1L..LOADS) runBlocking { users.get(id) }

            // The last loads may still be cancelling their timer on a load thread: wait for that condition, bounded.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
            while (runtime.timerQueueSize() > 0 && System.nanoTime() < deadline) Thread.onSpinWait()

            assertEquals(0, runtime.timerQueueSize(), "a cancelled timer waits in the queue until its deadline")
        } finally {
            caches.close()
        }
    }

    private companion object {
        /** Only so that a broken test fails instead of hanging; it is never what the test waits for. */
        const val SAFETY_SECONDS = 30L

        const val LOADS = 200L

        const val WAIT_SECONDS = 2L
    }
}
