// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.RecoveryStep
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** With test doubles and virtual time: §3.2 in `tiered`. */
class OutageTieredTest {
    /** One L2 and one channel; the channel writes `PUBLISH` and `SUBSCRIBE` into the same log as the L2 calls. */
    private class Env {
        val l2 = InMemoryL2Store()
        val hub = InMemoryBusHub(l2.events)
        val logger = CapturingLogger()
    }

    private fun TestScope.step(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }

    private fun TestScope.open(
        env: Env,
        checkpoints: Checkpoints = Checkpoints.NONE,
        startDown: String? = null,
    ): SmartCaches = tieredCaches(env.l2, env.hub.bus(), checkpoints = checkpoints, logger = env.logger, startDown = startDown)

    private fun SmartCaches.users(source: CountingSource): SmartCache<Long, UserDto> =
        cache("users", source = source::invoke) {
            ttl = 10.minutes
            localTtl = 1.minutes
            outageTtl = 10.seconds
        }

    private fun bytes(text: String) = text.toByteArray()

    @Test
    fun `a GET that Valkey does not answer enters outage mode, and the loaded value lives in L1 for outageTtl`() =
        runTest {
            val env = Env()
            env.l2.goDown()
            val caches = open(env)
            val source = CountingSource()
            val users = caches.users(source)

            assertEquals(UserDto("1", "name-1"), users.get(1))
            assertTrue(caches.isInOutage())
            users.get(1)
            assertEquals(1, source.calls, "the second get is served by L1")
            assertTrue(env.l2.events.none { it.startsWith("SET") }, "nothing is written to Valkey: ${env.l2.events}")

            step(9.seconds)
            users.get(1)
            assertEquals(1, source.calls, "still within outageTtl")
            step(2.seconds)
            users.get(1)
            assertEquals(2, source.calls, "outageTtl (10 s) passed")
            caches.close()
        }

    @Test
    fun `what L1 held before the outage keeps its localTtl`() =
        runTest {
            val env = Env()
            val caches = open(env)
            val source = CountingSource()
            val users = caches.users(source)
            users.get(1)
            env.l2.goDown()
            users.get(2)
            assertTrue(caches.isInOutage())

            step(30.seconds)
            users.get(1)
            assertEquals(2, source.calls, "key 1 is still in L1 after outageTtl")
            step(31.seconds)
            users.get(1)
            assertEquals(3, source.calls, "localTtl (1 min) passed")
            caches.close()
        }

    @Test
    fun `in outage mode nothing reaches Valkey but the probe, every 5 s`() =
        runTest {
            val env = Env()
            env.l2.goDown()
            val caches = open(env)
            val users = caches.users(CountingSource())
            users.get(1)
            val from = env.l2.events.size

            users.get(2)
            users.put(3, UserDto("3", "put"))
            users.invalidate(4)
            users.write(5) { "saved" }
            assertEquals(emptyList<String>(), env.l2.events.drop(from), "no call to Valkey and no notice")

            step(5.seconds)
            assertEquals(listOf("PROBE"), env.l2.events.drop(from))
            step(5.seconds)
            assertEquals(listOf("PROBE", "PROBE"), env.l2.events.drop(from))
            assertTrue(env.hub.published.isEmpty())
            caches.close()
        }

    @Test
    fun `on recovery the pending keys are deleted from L2 and published, then L1 is emptied, and the next get asks the source`() =
        runTest {
            val env = Env()
            env.l2.seed("app:users:3", bytes("old-3"))
            env.l2.seed("app:users:4", bytes("old-4"))
            val caches = open(env, Checkpoints(beforeRecoveryStep = { env.l2.events += "STEP $it" }))
            val source = CountingSource()
            val users = caches.users(source)
            env.l2.goDown()
            users.get(1)
            users.put(3, UserDto("3", "put"))
            users.invalidate(4)
            assertEquals(2L, caches.localEntryCount("users"), "1 (loaded) and 3 (put) are in L1")
            val announcedBeforeDeleted = mutableListOf<String>()
            env.hub.onPublish = {
                val key =
                    env.hub.published
                        .last()
                        .second
                        .substringAfterLast('\n')
                if (env.l2.peek("app:users:$key") != null) announcedBeforeDeleted += key
            }

            env.l2.recover()
            val from = env.l2.events.size
            step(5.seconds)

            val events = env.l2.events.drop(from)
            assertEquals(listOf("PROBE", "SUBSCRIBE app:inv", "STEP DELETE_PENDING"), events.take(3))
            assertEquals(listOf("STEP BUMP_MARKS", "STEP CLEAR_MEMORY", "STEP SWITCH"), events.takeLast(3))
            // Several keys at a time: between keys there is no order, but each notice follows its DEL.
            val deletions = events.drop(3).dropLast(3)
            assertEquals(
                listOf("DEL app:users:3", "DEL app:users:4", "PUBLISH app:inv", "PUBLISH app:inv"),
                deletions.sorted(),
            )
            assertEquals(emptyList<String>(), announcedBeforeDeleted)
            assertFalse(caches.isInOutage())
            assertNull(env.l2.peek("app:users:3"))
            assertNull(env.l2.peek("app:users:4"))
            assertEquals(
                listOf("users\n3", "users\n4"),
                env.hub.published
                    .map { it.second.substringAfter('\n') }
                    .sorted(),
            )
            assertEquals(0L, caches.localEntryCount("users"))

            users.get(1)
            assertEquals(2, source.calls, "the next get asks the source again")
            assertTrue(
                env.l2.events
                    .last()
                    .startsWith("SET-NX app:users:1"),
                "and is back to normal: ${env.l2.events}",
            )
            caches.close()
        }

    @Test
    fun `a load started during the outage stores nothing after the recovery`() =
        runTest {
            val env = Env()
            val gate = Gate()
            val caches = open(env, Checkpoints(afterSource = { if (it == "1") gate.pass() }))
            val source = CountingSource()
            val users = caches.users(source)
            env.l2.goDown()
            users.get(9)

            val loading = async { runCatching { users.get(1) } }
            gate.reached.await()
            env.l2.recover()
            step(5.seconds)
            assertFalse(caches.isInOutage())
            gate.release.complete(Unit)
            assertEquals(UserDto("1", "name-1"), loading.await().getOrThrow())

            assertEquals(0L, caches.localEntryCount("users"), "the late load kept nothing")
            users.get(1)
            assertEquals(3, source.calls, "key 1 is loaded again")
            caches.close()
        }

    @ParameterizedTest
    @EnumSource(RecoveryStep::class)
    internal fun `a write at each step of the recovery does not lose its key`(at: RecoveryStep) =
        runTest {
            val env = Env()
            env.l2.seed("app:users:7", bytes("old-7"))
            lateinit var users: SmartCache<Long, UserDto>
            var wrote = false
            val caches =
                open(
                    env,
                    Checkpoints(
                        beforeRecoveryStep = { current ->
                            if (current == at && !wrote) {
                                wrote = true
                                users.write(7) { "saved" }
                            }
                        },
                    ),
                )
            users = caches.users(CountingSource())
            env.l2.goDown()
            users.invalidate(1)
            users.get(1)
            env.l2.recover()

            step(5.seconds)

            assertTrue(wrote)
            assertFalse(caches.isInOutage())
            assertNull(env.l2.peek("app:users:7"), "the key of the write was deleted: ${env.l2.events}")
            assertTrue(env.hub.published.any { it.second.endsWith("users\n7") }, "and published")
            caches.close()
        }

    @Test
    fun `a write in the middle of the deletes of the recovery does not lose its key`() =
        runTest {
            val env = Env()
            env.l2.seed("app:users:7", bytes("old-7"))
            val caches = open(env)
            val users = caches.users(CountingSource())
            env.l2.goDown()
            users.invalidate(1)
            users.invalidate(7)
            users.get(1)
            env.l2.recover()
            var wrote = false
            env.l2.afterOp = { op, key ->
                if (op == L2Op.DELETE && key == "app:users:7" && !wrote) {
                    // Right after the DEL of key 7, and before the recovery ends: the write must not be lost.
                    wrote = true
                    env.l2.seed("app:users:7", bytes("old-again"))
                    users.write(7) { "saved" }
                }
            }

            step(5.seconds)

            assertTrue(wrote)
            assertFalse(caches.isInOutage())
            assertNull(env.l2.peek("app:users:7"), "the key of the write was deleted again: ${env.l2.events}")
            caches.close()
        }

    @Test
    fun `if the recovery fails it stays in outage mode and keeps the pending keys`() =
        runTest {
            val env = Env()
            env.l2.seed("app:users:1", bytes("old"))
            val caches = open(env)
            val users = caches.users(CountingSource())
            env.l2.goDown()
            users.get(9)
            users.invalidate(1)
            env.l2.stopFailing(L2Op.PROBE)

            step(5.seconds)
            assertTrue(caches.isInOutage(), "the DEL of the recovery failed")
            assertEquals(1, caches.pendingCount())
            assertTrue(env.hub.published.isEmpty())

            env.l2.recover()
            step(5.seconds)
            assertFalse(caches.isInOutage())
            assertNull(env.l2.peek("app:users:1"))
            assertEquals(0, caches.pendingCount())
            caches.close()
        }

    @Test
    fun `beyond 100 000 pending keys it warns once and the set stops growing`() =
        runTest {
            val env = Env()
            val caches = open(env)
            val users = caches.users(CountingSource())
            env.l2.goDown()
            users.get(0)

            for (key in 1L..100_005L) users.invalidate(key)

            assertEquals(100_000, caches.pendingCount())
            val warnings = env.logger.messages.filter { it.startsWith("WARNING") && "100000" in it }
            assertEquals(1, warnings.size, env.logger.messages.toString())
            caches.close()
        }

    @Test
    fun `entering and leaving outage mode log one line each, with no key`() =
        runTest {
            val env = Env()
            val caches = open(env)
            val users = caches.users(CountingSource())
            env.l2.goDown()
            users.get(1)
            users.invalidate(2)
            users.put(3, UserDto("3", "put"))
            step(5.seconds)
            step(5.seconds)
            env.l2.recover()
            step(5.seconds)

            val lines = env.logger.messages.filter { "outage mode" in it }
            assertEquals(2, lines.size, env.logger.messages.toString())
            assertTrue(lines[0].startsWith("WARNING"), lines[0])
            assertTrue(lines[1].startsWith("INFO"), lines[1])
            assertFalse(env.logger.text().contains("app:users"), env.logger.text())
            assertFalse(env.logger.text().contains("name-"), env.logger.text())
            caches.close()
        }

    @Test
    fun `put during the outage keeps the value in L1 for outageTtl and marks the key as pending`() =
        runTest {
            val env = Env()
            val caches = open(env)
            val source = CountingSource()
            val users = caches.users(source)
            env.l2.goDown()
            users.get(9)

            users.put(1, UserDto("1", "put"))

            assertEquals(UserDto("1", "put"), users.get(1))
            assertEquals(1, source.calls, "only key 9 was loaded")
            assertEquals(1, caches.pendingCount())
            step(11.seconds)
            assertEquals(UserDto("1", "name-1"), users.get(1), "outageTtl passed")
            caches.close()
        }

    @Test
    fun `a put or an invalidate whose order to L2 times out ends without error and becomes pending`() =
        runTest {
            val env = Env()
            val caches = open(env)
            val users = caches.users(CountingSource())
            env.l2.failAll(L2Op.SET)
            env.l2.failAll(L2Op.DELETE)
            env.l2.failAll(L2Op.PROBE)

            users.put(1, UserDto("1", "put"))
            assertTrue(caches.isInOutage())
            users.invalidate(2)

            assertEquals(2, caches.pendingCount(), "the SET and the DEL may or may not have been applied")
            assertTrue(env.hub.published.isEmpty(), "no notices during the outage")
            env.l2.recover()
            step(5.seconds)
            assertFalse(caches.isInOutage())
            assertTrue(env.l2.events.containsAll(listOf("DEL app:users:1", "DEL app:users:2")), env.l2.events.toString())
            caches.close()
        }

    @Test
    fun `a load whose SET times out keeps its value in L1 for outageTtl`() =
        runTest {
            val env = Env()
            val caches = open(env)
            val source = CountingSource()
            val users = caches.users(source)
            env.l2.failAll(L2Op.SET)
            env.l2.failAll(L2Op.PROBE)

            users.get(1)

            assertTrue(caches.isInOutage())
            assertEquals(1L, caches.localEntryCount("users"))
            step(11.seconds)
            users.get(1)
            assertEquals(2, source.calls)
            caches.close()
        }

    @Test
    fun `an order that Valkey refuses fails that operation and does not enter outage mode`() =
        runTest {
            val env = Env()
            val caches = open(env)
            val users = caches.users(CountingSource())
            env.l2.failAll(L2Op.DELETE, InMemoryL2Store.rejected())

            assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }

            assertFalse(caches.isInOutage())
            assertEquals(1, env.hub.published.size, "the notice is published all the same")
            step(5.seconds)
            assertTrue(env.l2.events.none { it == "PROBE" })
            caches.close()
        }

    @Test
    fun `tiered started during an outage subscribes on recovery, before going back to normal mode`() =
        runTest {
            val env = Env()
            env.l2.goDown()
            val caches = open(env, Checkpoints(beforeRecoveryStep = { env.l2.events += "STEP $it" }), startDown = "TimeoutException")
            val source = CountingSource()
            val users = caches.users(source)

            assertTrue(caches.isInOutage())
            assertTrue(
                env.logger.messages
                    .single()
                    .startsWith("WARNING"),
                env.logger.messages.toString(),
            )
            users.get(1)
            assertEquals(1, source.calls)
            step(5.seconds)
            assertEquals(0, env.hub.subscribeCalls.get(), "no subscription while the probe fails")

            env.l2.recover()
            env.hub.subscribeFailure = InMemoryL2Store.unavailable()
            step(5.seconds)
            assertTrue(caches.isInOutage(), "the subscription failed: still in outage mode")

            env.hub.subscribeFailure = null
            val from = env.l2.events.size
            step(5.seconds)
            assertFalse(caches.isInOutage())
            val after = env.l2.events.drop(from)
            assertTrue(after.indexOf("SUBSCRIBE app:inv") in 0 until after.indexOf("STEP SWITCH"), after.toString())
            caches.close()
        }

    @Test
    fun `afterL2Set runs after the SET of a load, written or not`() =
        runTest {
            val env = Env()
            val seen = mutableListOf<String>()
            val caches = open(env, Checkpoints(afterL2Set = { seen += it }))
            val users = caches.users(CountingSource())
            env.l2.seed("app:users:2", bytes("unreadable"))

            users.get(1)

            assertEquals(listOf("1"), seen)
            caches.close()
        }

    // A probe that fails for any reason other than "Valkey does not answer" is logged, and the probe
    // never dies. Every test of this round closes in `use`: an instance left open keeps its probe looping in virtual time.

    @Test
    fun `a probe that Valkey refuses is logged once with its class name, and the instance keeps probing`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(CountingSource())
                env.l2.goDown()
                users.get(1)
                env.l2.failAll(L2Op.PROBE, InMemoryL2Store.rejected("RequestException"))

                repeat(3) { step(5.seconds) }

                assertTrue(caches.isInOutage())
                assertEquals(3, env.l2.events.count { it == "PROBE" })
                val refused = env.logger.messages.filter { it.startsWith("WARNING") && "RequestException" in it }
                assertEquals(1, refused.size, env.logger.messages.toString())
                env.l2.recover()
                step(5.seconds)
                assertFalse(caches.isInOutage())
            }
        }

    @Test
    fun `a subscription that Valkey refuses during the recovery is logged once`() =
        runTest {
            val env = Env()
            env.l2.goDown()
            open(env, startDown = "TimeoutException").use { caches ->
                env.l2.recover()
                env.hub.subscribeFailure = InMemoryL2Store.rejected("RequestException")

                repeat(2) { step(5.seconds) }

                assertTrue(caches.isInOutage())
                val refused = env.logger.messages.count { it.startsWith("WARNING") && "RequestException" in it }
                assertEquals(1, refused, env.logger.messages.toString())
                env.hub.subscribeFailure = null
                step(5.seconds)
                assertFalse(caches.isInOutage())
            }
        }

    @Test
    fun `an unexpected exception of the probe is logged with its class name only`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(CountingSource())
                env.l2.goDown()
                users.get(1)
                env.l2.failAll(L2Op.PROBE, IllegalStateException("password=hunter2 key=app:users:1"))

                step(5.seconds)

                assertTrue(
                    env.logger.messages.any { it.startsWith("WARNING") && "IllegalStateException" in it },
                    env.logger.messages.toString(),
                )
                assertFalse(env.logger.text().contains("hunter2"), env.logger.text())
                assertFalse(env.logger.text().contains("app:users"), env.logger.text())
            }
        }

    @Test
    fun `an Error in the probe does not stop it`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(CountingSource())
                env.l2.goDown()
                users.get(1)
                env.l2.failAll(L2Op.PROBE, NotImplementedError("boom"))

                repeat(2) { step(5.seconds) }

                assertEquals(2, env.l2.events.count { it == "PROBE" }, "the probe ran again after the Error")
                assertTrue(
                    env.logger.messages.any { it.startsWith("WARNING") && "NotImplementedError" in it },
                    env.logger.messages.toString(),
                )
                env.l2.recover()
                step(5.seconds)
                assertFalse(caches.isInOutage())
            }
        }

    // The marks are bumped before the memory is emptied.

    @ParameterizedTest
    @EnumSource(RecoveryStep::class)
    internal fun `a load of the outage held before its store and released at each step of the recovery leaves nothing in memory`(
        at: RecoveryStep,
    ) = runTest {
        val env = Env()
        val gate = Gate()
        lateinit var loading: Deferred<Result<UserDto?>>
        val checkpoints =
            Checkpoints(
                beforeLocalStore = { if (it == "1") gate.pass() },
                beforeRecoveryStep = { step ->
                    if (step == at) {
                        gate.release.complete(Unit)
                        loading.await()
                    }
                },
            )
        open(env, checkpoints).use { caches ->
            val users = caches.users(CountingSource())
            env.l2.goDown()
            users.get(9)
            loading = async { runCatching { users.get(1) } }
            gate.reached.await()
            env.l2.recover()

            step(5.seconds)

            assertFalse(caches.isInOutage())
            assertTrue(loading.isCompleted)
            assertEquals(UserDto("1", "name-1"), loading.await().getOrThrow())
            assertEquals(0L, caches.localEntryCount("users"), "the load of the outage kept its value after the recovery")
        }
    }

    // A put or an invalidate that read "down", and then finds the recovery finished, goes to Valkey.

    private suspend fun TestScope.recoveredBetweenCheckAndNote(
        operation: suspend (SmartCache<Long, UserDto>) -> Unit,
        expected: List<String>,
    ) {
        val env = Env()
        val gate = Gate()
        open(env, Checkpoints(beforeNotePending = { if (it == "5") gate.pass() })).use { caches ->
            val users = caches.users(CountingSource())
            env.l2.goDown()
            users.get(9)
            val running = async { runCatching { operation(users) } }
            runCurrent()
            try {
                assertTrue(gate.reached.isCompleted, "the operation did not reach the checkpoint")
                env.l2.recover()
                step(5.seconds)
                assertFalse(caches.isInOutage())
                val from = env.l2.events.size

                gate.release.complete(Unit)
                runCurrent()

                assertTrue(running.isCompleted)
                running.await().getOrThrow()
                assertEquals(expected, env.l2.events.drop(from))
                assertEquals(0, caches.pendingCount())
            } finally {
                gate.release.complete(Unit)
                running.cancel()
            }
        }
    }

    @Test
    fun `an invalidate that finds the recovery finished before noting its key deletes it and publishes`() =
        runTest { recoveredBetweenCheckAndNote({ it.invalidate(5) }, listOf("DEL app:users:5", "PUBLISH app:inv")) }

    @Test
    fun `a put that finds the recovery finished before noting its key writes it and publishes`() =
        runTest { recoveredBetweenCheckAndNote({ it.put(5, UserDto("5", "put")) }, listOf("SET app:users:5", "PUBLISH app:inv")) }
}
