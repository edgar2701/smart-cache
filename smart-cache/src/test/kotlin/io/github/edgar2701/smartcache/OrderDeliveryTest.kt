// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.L2StoreException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** An order that was not sent because the instance was in outage mode while it waited for its turn (task 9.1). */
@OptIn(ExperimentalCoroutinesApi::class)
class OrderDeliveryTest {
    private fun refused() = L2StoreException("OutageMode", unavailable = true, refusedByOutage = true)

    private class Env(
        scope: TestScope,
    ) {
        val l2 = InMemoryL2Store()
        val hub = InMemoryBusHub()
        val logger = CapturingLogger()
        val caches = scope.tieredCaches(l2, hub.bus(), logger = logger)
        val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

        val warnings: List<String> get() = logger.messages.filter { it.startsWith("WARNING") }
    }

    /** The first [op] is refused for an outage that is already over when the caller hears of it. */
    private fun Env.refuseOnce(op: L2Op) {
        var refuse = true
        l2.hook = { called, _ ->
            if (called == op && refuse) {
                refuse = false
                throw L2StoreException("OutageMode", unavailable = true, refusedByOutage = true)
            }
        }
    }

    @Test
    fun `refused after the recovery, a delete is sent again and no outage starts`() =
        runTest {
            val env = Env(this)
            env.caches.use {
                env.users.get(1)
                env.refuseOnce(L2Op.DELETE)

                env.users.invalidate(1)

                assertNull(env.l2.peek("app:users:1"))
                assertFalse(env.caches.isInOutage())
                assertEquals(emptyList<String>(), env.warnings)
            }
        }

    @Test
    fun `refused after the recovery, a put is sent again and no outage starts`() =
        runTest {
            val env = Env(this)
            env.caches.use {
                env.refuseOnce(L2Op.SET)

                env.users.put(1, UserDto("1", "new"))

                assertTrue(env.l2.peek("app:users:1") != null)
                assertFalse(env.caches.isInOutage())
            }
        }

    @Test
    fun `refused after the recovery, the reads and writes of a load do not start an outage`() =
        runTest {
            for (op in listOf(L2Op.GET, L2Op.SET)) {
                val env = Env(this)
                env.caches.use {
                    env.refuseOnce(op)

                    env.users.get(1)

                    assertFalse(env.caches.isInOutage(), "$op")
                }
            }
        }

    @Test
    fun `refused after the recovery, a notice is sent again`() =
        runTest {
            val env = Env(this)
            env.caches.use {
                env.hub.publishFailure = refused()
                // The notice succeeds the second time.
                var attempts = 0
                env.l2.hook = { op, _ -> if (op == L2Op.DELETE) attempts = 0 }
                env.hub.onPublish = { if (++attempts == 2) env.hub.publishFailure = null }

                env.users.invalidate(1)

                assertEquals(2, env.hub.published.size)
                assertFalse(env.caches.isInOutage())
                assertEquals(emptyList<String>(), env.warnings)
            }
        }

    @Test
    fun `a notice refused during an outage leaves its key pending, without a line per key, and is sent on recovery`() =
        runTest {
            val env = Env(this)
            env.caches.use {
                // The outage starts while the notices wait: their DEL was answered, the notices are never sent.
                env.hub.publishFailure = refused()
                env.l2.afterOp = { op, _ -> if (op == L2Op.DELETE && !env.caches.isInOutage()) env.startOutage() }

                (1L..3L).forEach { env.users.invalidate(it) }
                assertEquals(3, env.caches.pendingCount())
                assertEquals(1, env.warnings.size, env.logger.text())

                env.hub.publishFailure = null
                env.l2.afterOp = { _, _ -> }
                env.l2.recover()
                val before = env.hub.published.size
                advanceTimeBy(5.seconds)
                runCurrent()

                assertFalse(env.caches.isInOutage())
                assertEquals(3, env.hub.published.size - before)
            }
        }

    /** A read without answer, which starts the outage mode while the probe keeps failing. */
    private suspend fun Env.startOutage() {
        l2.failAll(L2Op.GET)
        l2.failAll(L2Op.PROBE)
        users.get(99)
    }
}
