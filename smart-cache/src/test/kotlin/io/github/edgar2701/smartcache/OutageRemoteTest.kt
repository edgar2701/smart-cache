// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Brief, "Pruebas": §3.2 in `remote`, with and without `outageTtl` (decision F). */
class OutageRemoteTest {
    private fun TestScope.step(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }

    @Test
    fun `remote without outageTtl goes to the source with one load per key during the outage and keeps nothing`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.goDown()
            val gate = Gate()
            val caches = remoteCaches(l2, checkpoints = Checkpoints(afterSource = { if (it == "2") gate.pass() }))
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            users.get(1)
            assertTrue(caches.isInOutage())
            val from = l2.events.size

            val waiters = List(3) { async { runCatching { users.get(2) } } }
            gate.reached.await()
            gate.release.complete(Unit)
            assertTrue(waiters.awaitAll().all { it.getOrNull() == UserDto("2", "name-2") })
            assertEquals(2, source.calls, "one load for the three waiters of key 2")

            users.get(1)
            users.get(1)
            assertEquals(4, source.calls, "nothing is kept in memory: every get asks the source")
            assertEquals(0L, caches.localEntryCount("users"))
            assertEquals(emptyList<String>(), l2.events.drop(from), "no call to Valkey")
            caches.close()
        }

    @Test
    fun `remote with outageTtl behaves as tiered during the outage`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.goDown()
            val caches = remoteCaches(l2)
            val source = CountingSource()
            val users =
                caches.cache<Long, UserDto>("users", source = source::invoke) {
                    ttl = 10.minutes
                    outageTtl = 10.seconds
                }

            users.get(1)
            users.get(1)
            assertEquals(1, source.calls, "kept in memory for outageTtl")
            users.put(2, UserDto("2", "put"))
            assertEquals(UserDto("2", "put"), users.get(2))
            assertEquals(1, source.calls)
            assertEquals(1, caches.pendingCount())

            step(11.seconds)
            users.get(1)
            assertEquals(2, source.calls, "outageTtl passed")
            caches.close()
        }

    @Test
    fun `after the recovery remote with outageTtl reads Valkey again, not its memory`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.goDown()
            val caches = remoteCaches(l2)
            val source = CountingSource()
            val users =
                caches.cache<Long, UserDto>("users", source = source::invoke) {
                    ttl = 10.minutes
                    outageTtl = 1.minutes
                }
            users.get(1)
            l2.recover()
            step(5.seconds)
            assertFalse(caches.isInOutage())
            assertEquals(0L, caches.localEntryCount("users"), "memory emptied by the recovery")

            val from = l2.events.size
            users.get(1)
            users.get(1)

            assertEquals(2, l2.events.drop(from).count { it == "GET app:users:1" }, "every get reads Valkey: ${l2.events}")
            assertEquals(0L, caches.localEntryCount("users"), "normal remote keeps nothing in memory")
            caches.close()
        }

    @Test
    fun `invalidate and write during the outage are deleted from L2 on recovery`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.seed("app:users:1", "old-1".toByteArray())
            l2.seed("app:users:2", "old-2".toByteArray())
            l2.goDown()
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            users.invalidate(1)
            assertEquals("saved", users.write(2) { "saved" })
            assertEquals(2, caches.pendingCount())
            l2.recover()
            step(5.seconds)

            assertFalse(caches.isInOutage())
            assertNull(l2.peek("app:users:1"))
            assertNull(l2.peek("app:users:2"))
            caches.close()
        }

    @Test
    fun `remote started during an outage serves from the source and recovers`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.goDown()
            val logger = CapturingLogger()
            val caches = remoteCaches(l2, logger = logger, startDown = "TimeoutException")
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            assertTrue(caches.isInOutage())
            assertTrue(logger.messages.single().let { it.startsWith("WARNING") && "TimeoutException" in it }, logger.messages.toString())
            assertEquals(UserDto("1", "name-1"), users.get(1))
            assertTrue(l2.events.none { it.startsWith("GET") })

            l2.recover()
            step(5.seconds)
            assertFalse(caches.isInOutage())
            users.get(1)
            assertTrue(l2.events.contains("GET app:users:1"))
            caches.close()
        }
}
