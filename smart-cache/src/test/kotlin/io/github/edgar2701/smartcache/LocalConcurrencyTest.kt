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
        var invalidator: Thread? = null
        val reader = thread { runBlocking { users.get(1) } }
        try {
            assertTrue(inside.await(SAFETY_SECONDS, TimeUnit.SECONDS), "the load reached the store")

            invalidator =
                thread {
                    runBlocking { users.invalidate(1) }
                    invalidated.set(true)
                }
            // Wait for the condition, not for time: the drop is either queued behind the load or it finished.
            while (!caches.hasThreadWaitingForMark("users", "1") && !invalidated.get()) Thread.onSpinWait()

            assertTrue(caches.hasThreadWaitingForMark("users", "1"), "the drop waits for the load to finish storing")
            assertFalse(invalidated.get())
        } finally {
            proceed.countDown()
            reader.join()
            invalidator?.join()
        }

        runBlocking { users.get(1) }
        assertEquals(2, source.calls, "the invalidated value was not left in memory")
        caches.close()
    }

    private companion object {
        /** Only so that a broken test fails instead of hanging; it is never what the test waits for. */
        const val SAFETY_SECONDS = 30L
    }
}
