// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.L2StoreException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * With test doubles: notices between two instances A and B over one L2 and one in-memory bus.
 * Delivery in the bus is synchronous, so each assertion runs after the notice was handled.
 */
class TieredInvalidationTest {
    private class Pair2(
        val l2: InMemoryL2Store = InMemoryL2Store(),
        val hub: InMemoryBusHub = InMemoryBusHub(l2.events),
    )

    @Test
    fun `invalidate in A deletes L2 and the L1 of A and B, and the next get in B asks the source`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val source = CountingSource()
            val onA = a.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            val onB = b.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            onA.get(1)
            onB.get(1)
            assertEquals(1, source.calls, "B read what A stored in L2")
            assertEquals(1L, a.localEntryCount("users"))
            assertEquals(1L, b.localEntryCount("users"))

            onA.invalidate(1)

            assertNull(env.l2.peek("app:users:1"))
            assertEquals(0L, a.localEntryCount("users"))
            assertEquals(0L, b.localEntryCount("users"), "the notice removed B's entry")
            onB.get(1)
            assertEquals(2, source.calls, "B asks the source after the notice")
            a.close()
            b.close()
        }

    @Test
    fun `write in A deletes L2 and the L1 of A and B for every key, and B asks the source`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val source = CountingSource()
            val onA = a.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            val onB = b.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            onB.get(1)
            onB.get(2)
            onA.get(1)
            assertEquals(2L, b.localEntryCount("users"))

            val result = onA.write(1, 2) { "saved" }

            assertEquals("saved", result)
            assertNull(env.l2.peek("app:users:1"))
            assertNull(env.l2.peek("app:users:2"))
            assertEquals(0L, a.localEntryCount("users"))
            assertEquals(0L, b.localEntryCount("users"))
            onB.get(1)
            onB.get(2)
            assertEquals(4, source.calls)
            a.close()
            b.close()
        }

    @Test
    fun `put in A makes B read the new value, and put writes nothing in L1`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val source = CountingSource()
            val onA = a.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            val onB = b.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            assertEquals(UserDto("1", "name-1"), onB.get(1))
            val put = UserDto("1", "put")

            onA.put(1, put)

            assertEquals(0L, a.localEntryCount("users"), "put does not write L1 (§3)")
            assertEquals(0L, b.localEntryCount("users"))
            assertEquals(put, onB.get(1))
            assertEquals(put, onA.get(1))
            assertEquals(1, source.calls, "both read the put from L2")
            a.close()
            b.close()
        }

    @Test
    fun `the notice goes after the write or delete in L2, as originId, cache and key on prefix colon inv`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus(), originId = "origin-A")
            val users = a.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            users.invalidate(1)
            users.put(2, UserDto("2", "put"))
            users.write(3) { "saved" }

            assertEquals(
                listOf("DEL app:users:1", "PUBLISH app:inv", "SET app:users:2", "PUBLISH app:inv", "DEL app:users:3", "PUBLISH app:inv"),
                env.l2.events.toList(),
            )
            assertEquals(
                listOf("origin-A\nusers\n1", "origin-A\nusers\n2", "origin-A\nusers\n3"),
                env.hub.published.map { it.second },
            )
            assertTrue(env.hub.published.all { it.first == "app:inv" })
            a.close()
        }

    @Test
    fun `one channel for every cache of a SmartCaches, and a notice only touches its own cache`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val usersA = a.cache<String, String>("users", source = { "u" }) { ttl = 10.minutes }
            val textsA = a.cache<String, String>("texts", source = { "t" }) { ttl = 10.minutes }
            val usersB = b.cache<String, String>("users", source = { "u" }) { ttl = 10.minutes }
            val textsB = b.cache<String, String>("texts", source = { "t" }) { ttl = 10.minutes }
            usersB.get("k")
            textsB.get("k")

            textsA.invalidate("k")

            assertEquals(1L, b.localEntryCount("users"), "the same key of another cache stays")
            assertEquals(0L, b.localEntryCount("texts"))
            usersA.invalidate("k")
            assertEquals(0L, b.localEntryCount("users"))
            assertEquals(
                setOf("app:inv"),
                env.hub.published
                    .map { it.first }
                    .toSet(),
            )
            a.close()
            b.close()
        }

    @Test
    fun `a key with newlines reaches the other instance whole`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val onA = a.cache<String, String>("texts", source = { "v" }) { ttl = 10.minutes }
            val onB = b.cache<String, String>("texts", source = { "v" }) { ttl = 10.minutes }
            onB.get("a\nb")
            onB.get("a")

            onA.invalidate("a\nb")

            assertEquals(1L, b.localEntryCount("texts"), "only 'a\\nb' was removed, 'a' stays")
            a.close()
            b.close()
        }

    @Test
    fun `an own notice, a malformed one and one of an unknown cache are ignored`() =
        runTest {
            val env = Pair2()
            val logger = CapturingLogger()
            val a = tieredCaches(env.l2, env.hub.bus(), originId = "origin-A", logger = logger)
            val users = a.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            users.get(1)
            val readsBefore = env.l2.gets

            for (payload in listOf("origin-A\nusers\n1", "garbage", "x\nusers", "\nusers\n1", "x\n\n1", "x\nusers\n", "x\nunknown\n1")) {
                env.hub.inject("app:inv", payload)
            }

            assertEquals(1L, a.localEntryCount("users"), "nothing was removed")
            users.get(1)
            assertEquals(readsBefore, env.l2.gets, "the value still comes from L1")
            assertFalse(logger.text().contains("garbage"), "a malformed message is not logged: ${logger.text()}")
            a.close()
        }

    @Test
    fun `a duplicated notice does no harm`() =
        runTest {
            val env = Pair2()
            env.hub.duplicate = true
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val source = CountingSource()
            val onA = a.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            val onB = b.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            onB.get(1)

            onA.invalidate(1)

            assertEquals(0L, b.localEntryCount("users"))
            assertEquals(UserDto("1", "name-1"), onB.get(1))
            assertEquals(UserDto("1", "name-1"), onB.get(1))
            assertEquals(2, source.calls, "one reload, then L1 again")
            assertEquals(1L, b.localEntryCount("users"))
            a.close()
            b.close()
        }

    @Test
    fun `a late copy of a notice only makes the other instance read L2 again`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val source = CountingSource()
            val onA = a.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            val onB = b.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            env.hub.hold = true
            onA.invalidate(1)
            onB.get(1)
            assertEquals(1L, b.localEntryCount("users"))

            env.hub.releaseHeld()

            assertEquals(0L, b.localEntryCount("users"))
            assertEquals(UserDto("1", "name-1"), onB.get(1))
            assertEquals(1, source.calls, "the value comes from L2")
            a.close()
            b.close()
        }

    @Test
    fun `a lost notice leaves the old value in the other instance for localTtl at most`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val options: CacheOptionsBuilder.() -> Unit = {
                ttl = 10.minutes
                localTtl = 30.seconds
            }
            val onA = a.cache<Long, UserDto>("users", source = { null }, options = options)
            val onB = b.cache<Long, UserDto>("users", source = { null }, options = options)
            onA.put(1, UserDto("1", "old"))
            assertEquals("old", onB.get(1)!!.name)
            env.hub.loseNext()

            onA.put(1, UserDto("1", "new"))

            assertEquals("old", onB.get(1)!!.name, "the notice was lost: B serves its L1")
            advanceTimeByMillis(30.seconds.inWholeMilliseconds - 1)
            assertEquals("old", onB.get(1)!!.name)
            advanceTimeByMillis(1)
            assertEquals("new", onB.get(1)!!.name, "after localTtl B reads L2")
            a.close()
            b.close()
        }

    @Test
    fun `two simultaneous puts leave in L1 nothing different from L2`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val onA = a.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }
            val onB = b.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }
            onA.get("k")
            onB.get("k")
            // A's SET waits until B's SET is applied: the SETs land in the opposite order of the calls.
            val bApplied = CompletableDeferred<Unit>()
            var sets = 0
            env.l2.hook = { op, _ -> if (op == L2Op.SET && ++sets == 1) bApplied.await() }
            env.l2.afterOp = { op, _ -> if (op == L2Op.SET && sets == 2) bApplied.complete(Unit) }

            val putA = async { onA.put("k", "from-A") }
            runCurrent()
            val putB = async { onB.put("k", "from-B") }
            putA.await()
            putB.await()

            val inL2 = env.l2.peek("app:texts:k")!!.decodeToString()
            assertEquals("from-A", inL2, "A's SET was the last one")
            assertEquals(inL2, onA.get("k"))
            assertEquals(inL2, onB.get("k"))
            a.close()
            b.close()
        }

    @Test
    fun `two simultaneous puts in one instance leave in L1 nothing different from L2`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val onA = a.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }
            val secondApplied = CompletableDeferred<Unit>()
            var sets = 0
            env.l2.hook = { op, _ -> if (op == L2Op.SET && ++sets == 1) secondApplied.await() }
            env.l2.afterOp = { op, _ -> if (op == L2Op.SET && sets == 2) secondApplied.complete(Unit) }

            val first = async { onA.put("k", "first") }
            runCurrent()
            val second = async { onA.put("k", "second") }
            first.await()
            second.await()

            assertEquals("first", env.l2.peek("app:texts:k")!!.decodeToString())
            assertEquals("first", onA.get("k"))
            a.close()
        }

    @Test
    fun `a publish that fails is logged without secrets and the operations succeed`() =
        runTest {
            val env = Pair2()
            // Refused: a notice without an answer is outage mode (§3.2, UnansweredNoticeTest).
            env.hub.publishFailure = L2StoreException("ClosingException", unavailable = false)
            val logger = CapturingLogger()
            val a = tieredCaches(env.l2, env.hub.bus(), logger = logger)
            a.use {
                val users = a.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
                users.get(1)

                users.invalidate(1)
                users.put(2, UserDto("2", "VALUE-SECRET"))
                assertEquals("saved", users.write(3) { "saved" })

                assertFalse(a.isInOutage(), "a refused notice is not outage mode")
                assertNull(env.l2.peek("app:users:1"))
                assertEquals(3, env.hub.published.size, "every publish was tried")
                val warnings = logger.messages.filter { it.startsWith("WARNING") }
                assertEquals(3, warnings.size, logger.text())
                assertTrue(warnings.all { it.contains("ClosingException") }, logger.text())
                for (secret in listOf("app:users", "VALUE-SECRET", "name-1", "\nusers\n")) {
                    assertFalse(logger.text().contains(secret), "'$secret' in the log: ${logger.text()}")
                }
            }
        }

    @Test
    fun `an unexpected publish error holding secrets is logged by class name only`() =
        runTest {
            val env = Pair2()
            env.hub.publishFailure = IllegalStateException("password=hunter2 key=app:users:1")
            val logger = CapturingLogger()
            val a = tieredCaches(env.l2, env.hub.bus(), logger = logger)
            val users = a.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            users.invalidate(1)

            assertTrue(logger.text().contains("IllegalStateException"), logger.text())
            assertFalse(logger.text().contains("hunter2"))
            assertFalse(logger.text().contains("app:users:1"))
            a.close()
        }

    @Test
    fun `put and invalidate publish even when L2 refuses them, then throw as in remote`() =
        runTest {
            val env = Pair2()
            env.l2.failAll(L2Op.SET, InMemoryL2Store.rejected())
            env.l2.failAll(L2Op.DELETE, InMemoryL2Store.rejected())
            val a = tieredCaches(env.l2, env.hub.bus())
            val b = tieredCaches(env.l2, env.hub.bus())
            val onA = a.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            b.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            env.l2.seed("app:users:1", "x".toByteArray())
            env.l2.seed("app:users:2", "y".toByteArray())

            assertThrowsSuspend<SmartCacheException> { onA.invalidate(1) }
            assertThrowsSuspend<SmartCacheException> { onA.put(2, UserDto("2", "put")) }

            assertEquals(2, env.hub.published.size, "§3: always drop and publish")
            assertEquals(0L, b.localEntryCount("users"))
            a.close()
            b.close()
        }

    @Test
    fun `a notice that arrives after close is ignored`() =
        runTest {
            val env = Pair2()
            val a = tieredCaches(env.l2, env.hub.bus())
            val bBus = env.hub.bus()
            val b = tieredCaches(env.l2, bBus)
            val onA = a.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            b.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            b.close()

            onA.invalidate(1)
            bBus.deliver("other\nusers\n1")

            assertEquals(1, bBus.closeCalls, "close closed the bus")
            a.close()
        }

    private fun kotlinx.coroutines.test.TestScope.advanceTimeByMillis(millis: Long) {
        testScheduler.advanceTimeBy(millis.milliseconds)
        testScheduler.runCurrent()
    }
}
