// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.minutes

/**
 * Real threads: a notice that GLIDE hands over on its own thread while a load holds the lock of the mark, between
 * the check and the store in L1 (§3, `guardarEnL1`). The notice waits for the lock, then removes the stored value.
 */
class TieredConcurrencyTest {
    @Test
    fun `a notice from another thread while the load stores in L1 removes the value`() {
        val inside = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val hub = InMemoryBusHub()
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
                InMemoryL2Store(),
                "app",
                bus = hub.bus(),
            )
        val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
        val delivered = AtomicBoolean(false)
        try {
            val reader = thread { runBlocking { users.get(1) } }
            assertTrue(inside.await(SAFETY_SECONDS, TimeUnit.SECONDS), "the load reached the store")
            val notifier =
                thread {
                    hub.inject("app:inv", "other-instance\nusers\n1")
                    delivered.set(true)
                }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SAFETY_SECONDS)
            while (!caches.hasThreadWaitingForMark("users", "1") && !delivered.get()) {
                check(System.nanoTime() < deadline && notifier.isAlive) { "the notice neither waited nor finished" }
                Thread.onSpinWait()
            }
            proceed.countDown()
            reader.join(TimeUnit.SECONDS.toMillis(SAFETY_SECONDS))
            notifier.join(TimeUnit.SECONDS.toMillis(SAFETY_SECONDS))

            assertTrue(delivered.get())
            assertEquals(0L, caches.localEntryCount("users"), "the notice removed what the load stored")
        } finally {
            proceed.countDown()
            caches.close()
        }
    }

    private companion object {
        const val SAFETY_SECONDS = 10L
    }
}
