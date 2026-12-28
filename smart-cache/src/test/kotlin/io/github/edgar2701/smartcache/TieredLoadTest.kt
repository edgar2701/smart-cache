// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** With test doubles: §3's `get` in `tiered` (L1, then L2, then the source) step by step. */
class TieredLoadTest {
    private fun TestScope.advance(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }

    @Test
    fun `the first get loads and stores in L2 and L1, the second comes from L1 without touching L2`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = tieredCaches(l2, InMemoryBusHub().bus())
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val first = users.get(1)
            val second = users.get(1)

            assertSame(first, second, "the same object, from L1")
            assertEquals(1, source.calls)
            assertEquals(listOf("GET app:users:1", "SET-NX app:users:1"), l2.events.toList())
            assertEquals(10.minutes, l2.setCalls.single().ttl, "L2 keeps the value for ttl")
            caches.close()
        }

    @Test
    fun `a value read from L2 is stored in L1`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.seed("app:texts:k", "from-L2".toByteArray())
            val caches = tieredCaches(l2, InMemoryBusHub().bus())
            val texts = caches.cache<String, String>("texts", source = { "source" }) { ttl = 10.minutes }

            assertEquals("from-L2", texts.get("k"))
            assertEquals("from-L2", texts.get("k"))

            assertEquals(1, l2.gets)
            assertEquals(1L, caches.localEntryCount("texts"))
            caches.close()
        }

    @Test
    fun `L1 keeps an entry for localTtl, then the value is read from L2 again`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = tieredCaches(l2, InMemoryBusHub().bus())
            val source = CountingSource()
            val users =
                caches.cache<Long, UserDto>("users", source = source::invoke) {
                    ttl = 10.minutes
                    localTtl = 20.seconds
                }
            users.get(1)

            advance(20.seconds - 1.milliseconds)
            users.get(1)
            assertEquals(1, l2.gets, "still in L1")
            advance(1.milliseconds)
            users.get(1)

            assertEquals(2, l2.gets, "L1 expired after localTtl")
            assertEquals(1, source.calls, "L2 still had it")
            caches.close()
        }

    @Test
    fun `localTtl defaults to the smaller of ttl and one minute`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = tieredCaches(l2, InMemoryBusHub().bus())
            val long = caches.cache<String, String>("long", source = { "v" }) { ttl = 10.minutes }
            val short = caches.cache<String, String>("short", source = { "v" }) { ttl = 30.seconds }
            long.get("k")
            short.get("k")

            // Every read that misses L1 is a GET in L2: the count tells whether L1 still had the entry.
            fun readsOf(name: String) = l2.events.count { it == "GET app:$name:k" }

            advance(30.seconds - 1.milliseconds)
            short.get("k")
            assertEquals(1, readsOf("short"), "still in L1")
            advance(1.milliseconds)
            short.get("k")
            assertEquals(2, readsOf("short"), "ttl 30 s: L1 for 30 s")
            long.get("k")
            assertEquals(1, readsOf("long"))
            advance(30.seconds - 1.milliseconds)
            long.get("k")
            assertEquals(1, readsOf("long"), "still in L1")
            advance(1.milliseconds)
            long.get("k")
            assertEquals(2, readsOf("long"), "ttl 10 min: L1 for 1 min")
            caches.close()
        }

    @Test
    fun `NX that finds another value returns the loaded value without storing it in L1`() =
        runTest {
            val l2 = InMemoryL2Store()
            val checkpoints = Checkpoints(afterSource = { l2.seed("app:texts:k", "other".toByteArray()) })
            val caches = tieredCaches(l2, InMemoryBusHub().bus(), checkpoints = checkpoints)
            val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }

            assertEquals("loaded", texts.get("k"))

            assertEquals(0L, caches.localEntryCount("texts"))
            assertEquals("other", l2.peek("app:texts:k")!!.decodeToString())
            caches.close()
        }

    @Test
    fun `unreadable bytes in L2 are reloaded, overwritten without NX and stored in L1`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.seed("app:texts:k", byteArrayOf(0xC3.toByte(), 0x28))
            val caches = tieredCaches(l2, InMemoryBusHub().bus())
            val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }

            assertEquals("loaded", texts.get("k"))

            assertFalse(l2.setCalls.single().onlyIfAbsent)
            assertEquals("loaded", l2.peek("app:texts:k")!!.decodeToString())
            assertEquals(1L, caches.localEntryCount("texts"))
            caches.close()
        }

    @Test
    fun `a null from the source is returned and stored nowhere`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = tieredCaches(l2, InMemoryBusHub().bus())
            val source = CountingSource { null }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            assertNull(users.get(1))
            assertNull(users.get(1))

            assertEquals(2, source.calls)
            assertEquals(0L, caches.localEntryCount("users"))
            assertTrue(l2.setCalls.isEmpty())
            caches.close()
        }

    @Test
    fun `a value that cannot be encoded is returned and stored nowhere`() =
        runTest {
            val l2 = InMemoryL2Store()
            val logger = CapturingLogger()
            val caches = tieredCaches(l2, InMemoryBusHub().bus(), logger = logger)
            val bombs = caches.cache<String, Bomb>("bombs", source = { Bomb("TOPSECRET-VALUE") }) { ttl = 10.minutes }

            bombs.get("k")

            assertTrue(l2.setCalls.isEmpty())
            assertEquals(0L, caches.localEntryCount("bombs"))
            assertFalse(logger.text().contains("TOPSECRET"))
            caches.close()
        }

    @Test
    fun `an L2 read that Valkey refuses falls back to the source, and the value goes to L1 once L2 has it`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.failAll(L2Op.GET, InMemoryL2Store.rejected())
            val caches = tieredCaches(l2, InMemoryBusHub().bus())
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            assertEquals(UserDto("1", "name-1"), users.get(1))
            users.get(1)

            assertEquals(1, source.calls)
            assertEquals(1L, caches.localEntryCount("users"))
            caches.close()
        }

    @Test
    fun `a store in L2 that Valkey refuses after a load returns the value without keeping it in L1`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.failAll(L2Op.SET, InMemoryL2Store.rejected())
            val caches = tieredCaches(l2, InMemoryBusHub().bus())
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            assertEquals(UserDto("1", "name-1"), users.get(1))

            assertEquals(0L, caches.localEntryCount("users"), "L1 never holds what L2 does not")
            caches.close()
        }

    @Test
    fun `loadTimeout applies only to the source, and nothing is stored`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = tieredCaches(l2, InMemoryBusHub().bus())
            val users =
                caches.cache<Long, UserDto>("users", source = { awaitCancellation() }) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }

            val waiter = async { runCatching { users.get(1) } }
            runCurrent()
            advance(5.seconds)

            assertTrue(waiter.await().exceptionOrNull() is LoadTimeoutException)
            assertEquals(0L, caches.localEntryCount("users"))
            assertTrue(l2.setCalls.isEmpty())
            caches.close()
        }

    /** Where a load is stopped while a notice arrives from another instance. */
    private enum class Step { AFTER_MARK, DURING_L2_READ, AFTER_SOURCE, BEFORE_L2_STORE, AFTER_L2_STORE, BEFORE_L1_STORE }

    @Test
    fun `a notice during a load from the source keeps the value out of L1, at every step of the load`() {
        for (step in Step.values()) {
            runTest {
                val l2 = InMemoryL2Store()
                val hub = InMemoryBusHub()
                val gate = Gate()
                val checkpoints =
                    when (step) {
                        Step.AFTER_MARK -> Checkpoints(afterMark = { gate.pass() })
                        Step.AFTER_SOURCE -> Checkpoints(afterSource = { gate.pass() })
                        Step.BEFORE_L2_STORE -> Checkpoints(beforeStore = { gate.pass() })
                        Step.BEFORE_L1_STORE -> Checkpoints(beforeLocalStore = { gate.pass() })
                        else -> Checkpoints.NONE
                    }
                when (step) {
                    Step.DURING_L2_READ -> l2.afterOp = { op, _ -> if (op == L2Op.GET) gate.pass() }
                    Step.AFTER_L2_STORE -> l2.afterOp = { op, _ -> if (op == L2Op.SET) gate.pass() }
                    else -> Unit
                }
                val caches = tieredCaches(l2, hub.bus(), checkpoints = checkpoints)
                val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

                val loading = async { users.get(1) }
                gate.reached.await()
                hub.inject("app:inv", "other-instance\nusers\n1")
                gate.release.complete(Unit)

                assertEquals(UserDto("1", "name-1"), loading.await(), "$step: the waiter gets the loaded value")
                assertEquals(0L, caches.localEntryCount("users"), "$step: the value reached L1")
                caches.close()
            }
        }
    }

    @Test
    fun `a notice during a load from L2 keeps the value out of L1, at every step of the load`() {
        for (step in listOf(Step.AFTER_MARK, Step.DURING_L2_READ, Step.BEFORE_L1_STORE)) {
            runTest {
                val l2 = InMemoryL2Store()
                l2.seed("app:texts:k", "old".toByteArray())
                val hub = InMemoryBusHub()
                val gate = Gate()
                val checkpoints =
                    when (step) {
                        Step.AFTER_MARK -> Checkpoints(afterMark = { gate.pass() })
                        Step.BEFORE_L1_STORE -> Checkpoints(beforeLocalStore = { gate.pass() })
                        else -> Checkpoints.NONE
                    }
                if (step == Step.DURING_L2_READ) l2.afterOp = { op, _ -> if (op == L2Op.GET) gate.pass() }
                val caches = tieredCaches(l2, hub.bus(), checkpoints = checkpoints)
                val texts = caches.cache<String, String>("texts", source = { "source" }) { ttl = 10.minutes }

                val loading = async { texts.get("k") }
                gate.reached.await()
                hub.inject("app:inv", "other-instance\ntexts\nk")
                gate.release.complete(Unit)

                assertEquals("old", loading.await(), step.name)
                assertEquals(0L, caches.localEntryCount("texts"), "$step: the value reached L1")
                caches.close()
            }
        }
    }

    @Test
    fun `a notice after the value reached L1 removes it`() =
        runTest {
            val l2 = InMemoryL2Store()
            val hub = InMemoryBusHub()
            val gate = Gate()
            val caches = tieredCaches(l2, hub.bus(), checkpoints = Checkpoints(afterStore = { gate.pass() }))
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            val loading = async { users.get(1) }
            gate.reached.await()
            hub.inject("app:inv", "other-instance\nusers\n1")
            gate.release.complete(Unit)
            loading.await()

            assertEquals(0L, caches.localEntryCount("users"))
            caches.close()
        }

    /**
     * With unreadable bytes in L2 the load stores without NX. A `put` of the same instance that runs after the load
     * checked its mark and before it sent its SET is not overwritten: the mark is checked again before the SET is handed
     * over, and it is not sent.
     */
    @Test
    fun `regression - a put between the mark check and the SET of a load over unreadable bytes is not lost in L2`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.seed("app:texts:k", byteArrayOf(0xC3.toByte(), 0x28))
            val hub = InMemoryBusHub()
            val gate = Gate()
            val caches =
                tieredCaches(LimitedL2Store(l2), hub.bus(), checkpoints = Checkpoints(beforeStore = { gate.pass() }))
            val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }

            val loading = async { texts.get("k") }
            gate.reached.await()
            texts.put("k", "put")
            gate.release.complete(Unit)

            assertEquals("loaded", loading.await())
            assertEquals("put", l2.peek("app:texts:k")!!.decodeToString(), "the load overwrote the put: ${l2.events}")
            assertEquals(listOf("SET app:texts:k"), l2.events.filter { it.startsWith("SET") }, "only the put's SET")
            assertEquals(0L, caches.localEntryCount("texts"), "L1 does not keep the loaded value")
            assertEquals(1, hub.published.size, "the put published its notice")
            assertEquals("put", texts.get("k"))
            caches.close()
        }

    /** The window between instances (§3.3): the SET of A's load is handed over before the notice of B's `put` arrives. */
    @Test
    fun `regression - a put of another instance whose notice is late is overwritten by a load over unreadable bytes`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.seed("app:texts:k", byteArrayOf(0xC3.toByte(), 0x28))
            val hub = InMemoryBusHub()
            val gate = Gate()
            val a =
                tieredCaches(LimitedL2Store(l2), hub.bus(), checkpoints = Checkpoints(beforeStore = { gate.pass() }))
            val b = tieredCaches(LimitedL2Store(l2), hub.bus())
            val onA = a.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }
            val onB = b.cache<String, String>("texts", source = { "source of B" }) { ttl = 10.minutes }

            val loading = async { onA.get("k") }
            gate.reached.await()
            hub.hold = true
            onB.put("k", "put")
            gate.release.complete(Unit)

            assertEquals("loaded", loading.await())
            assertEquals("loaded", l2.peek("app:texts:k")!!.decodeToString(), "the known window: the load's SET wins")
            hub.releaseHeld()
            assertEquals(0L, a.localEntryCount("texts"), "the notice removes it from the L1 of A")
            assertEquals("loaded", onB.get("k"), "but L2 holds it, also for the instance of the put")
            a.close()
            b.close()
        }
}
