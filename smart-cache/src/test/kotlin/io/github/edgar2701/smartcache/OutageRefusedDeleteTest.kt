// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.InvalidationBus
import io.github.edgar2701.smartcache.internal.RecoveryStep
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The three ways of §3.2 to behave for a key whose `DEL` the recovery could not get accepted. */
internal enum class RefusedMode { TIERED, REMOTE, REMOTE_WITH_OUTAGE_TTL }

/** §3.2, a `DEL` that Valkey refuses during the recovery (task 10.1), with test doubles and virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class OutageRefusedDeleteTest {
    private class Env {
        val l2 = InMemoryL2Store()
        val hub = InMemoryBusHub(l2.events)
        val logger = CapturingLogger()

        /** The value the source of truth has now. */
        var version = "old"

        /** How many more `DEL`s Valkey refuses; `Int.MAX_VALUE` is all of them. */
        var refusals = 0

        val source = CountingSource { UserDto(it.toString(), version) }

        init {
            l2.hook = { op, _ ->
                if (op == L2Op.DELETE && refusals > 0) {
                    if (refusals != Int.MAX_VALUE) refusals--
                    throw InMemoryL2Store.rejected()
                }
            }
        }

        fun dels(key: Long): Int = l2.events.count { it == "DEL app:users:$key" }

        fun warnings(from: Int = 0): List<String> = logger.messages.drop(from).filter { it.startsWith("WARNING") }
    }

    private fun TestScope.step(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }

    private fun TestScope.open(
        env: Env,
        mode: RefusedMode = RefusedMode.TIERED,
        checkpoints: Checkpoints = Checkpoints.NONE,
    ): SmartCaches =
        if (mode == RefusedMode.TIERED) {
            tieredCaches(env.l2, env.hub.bus(), checkpoints = checkpoints, logger = env.logger)
        } else {
            remoteCaches(env.l2, checkpoints = checkpoints, logger = env.logger)
        }

    private fun SmartCaches.users(
        env: Env,
        mode: RefusedMode = RefusedMode.TIERED,
        life: Duration = 10.minutes,
        name: String = "users",
    ): SmartCache<Long, UserDto> =
        cache(name, source = env.source::invoke) {
            ttl = life
            if (mode == RefusedMode.TIERED) localTtl = minOf(life, 5.minutes)
            if (mode != RefusedMode.REMOTE) outageTtl = 10.seconds
        }

    /**
     * L2 holds the old value of [keys], the source changes, the keys are invalidated while Valkey does not answer, and
     * the recovery runs with [refusals] `DEL`s refused. It ends 5 s after the outage began, when the instance switched.
     */
    private suspend fun TestScope.refuseOnRecovery(
        env: Env,
        users: SmartCache<Long, UserDto>,
        keys: List<Long> = listOf(1L),
        refusals: Int = Int.MAX_VALUE,
    ) {
        keys.forEach { users.get(it) }
        keys.forEach { assertTrue(env.l2.peek("app:users:$it") != null, "L2 holds the old value of $it") }
        env.version = "new"
        env.l2.goDown()
        keys.forEach { users.invalidate(it) }
        env.refusals = refusals
        env.l2.recover()
        step(5.seconds)
    }

    // 1. The reproduction.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `REPRODUCTION a DEL refused once during the recovery must not leave the old value being served`(mode: RefusedMode) =
        runTest {
            val env = Env()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                val other = if (mode == RefusedMode.TIERED) open(env, mode) else null
                try {
                    val onOther = other?.users(env, mode)
                    onOther?.get(1)

                    refuseOnRecovery(env, users, refusals = 1)

                    assertFalse(caches.isInOutage(), "a refusal does not keep the instance down")
                    assertEquals(UserDto("1", "new"), users.get(1), "right after the recovery, before any retry")
                    // Allowed to still be the old one: it puts the old value of L2 in the L1 of the other instance.
                    onOther?.get(1)
                    val from = env.l2.events.size

                    step(5.seconds)

                    assertNull(env.l2.peek("app:users:1"), "the retry deleted the old value: ${env.l2.events}")
                    val expected = listOf("DEL app:users:1") + if (mode == RefusedMode.TIERED) listOf("PUBLISH app:inv") else emptyList()
                    assertEquals(expected, env.l2.events.drop(from), "the retry, and then its notice")
                    assertEquals(UserDto("1", "new"), users.get(1))
                    if (onOther != null) assertEquals(UserDto("1", "new"), onOther.get(1), "the notice reached the other instance")
                } finally {
                    other?.close()
                }
            }
        }

    // The rounds.

    @Test
    fun `the first retry round starts 5 s after the return to normal mode and each next one 5 s after the previous`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env)
                refuseOnRecovery(env, users)
                val atSwitch = env.dels(1)

                step(5.seconds - 1.milliseconds)
                assertEquals(atSwitch, env.dels(1), "not before 5 s")
                step(1.milliseconds)
                assertEquals(atSwitch + 1, env.dels(1), "first round at 5 s")
                step(5.seconds - 1.milliseconds)
                assertEquals(atSwitch + 1, env.dels(1), "not before 5 s after the previous round")
                step(1.milliseconds)
                assertEquals(atSwitch + 2, env.dels(1), "second round")
            }
        }

    // 2. Always refused.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a DEL refused always does not keep the instance down and get returns the new value`(mode: RefusedMode) =
        runTest {
            val env = Env()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode, life = 1.minutes)
                refuseOnRecovery(env, users)

                assertFalse(caches.isInOutage())
                assertEquals(UserDto("1", "new"), users.get(1))
                repeat(6) { step(5.seconds) }
                assertFalse(caches.isInOutage())
                assertEquals(UserDto("1", "new"), users.get(1), "still the new one after several refused rounds")
            }
        }

    @Test
    fun `the retries of a key refused always stop once the ttl of its cache has passed`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env, life = 1.minutes)
                refuseOnRecovery(env, users)
                val atSwitch = env.dels(1)

                repeat(10) { step(5.seconds) }
                assertEquals(atSwitch + 10, env.dels(1), "one retry per round while ttl has not passed")

                repeat(4) { step(5.seconds) }
                val atExpiry = env.dels(1)
                repeat(6) { step(5.seconds) }
                assertEquals(atExpiry, env.dels(1), "no retry after ttl")
                val from = env.l2.events.size
                users.get(1)
                assertTrue("GET app:users:1" in env.l2.events.drop(from), "the key is out of the set: get reads L2 again")
            }
        }

    @Test
    fun `each cache expires its undeleted keys with its own ttl`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val short = caches.users(env, life = 30.seconds, name = "short")
                val long = caches.users(env, life = 2.minutes, name = "long")
                env.l2.goDown()
                short.invalidate(1)
                long.invalidate(1)
                env.refusals = Int.MAX_VALUE
                env.l2.recover()
                step(5.seconds)

                repeat(8) { step(5.seconds) }
                val shortDels = env.l2.events.count { it == "DEL app:short:1" }
                val longDels = env.l2.events.count { it == "DEL app:long:1" }
                repeat(4) { step(5.seconds) }

                assertEquals(shortDels, env.l2.events.count { it == "DEL app:short:1" }, "ttl of 30 s passed")
                assertEquals(longDels + 4, env.l2.events.count { it == "DEL app:long:1" }, "ttl of 2 min has not")
            }
        }

    @Test
    fun `several keys refused in one recovery log one warning with their number and the class name`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env)
                refuseOnRecovery(env, users, keys = THREE_KEYS)
                repeat(3) { step(5.seconds) }

                val refused = env.warnings().filter { "RequestException" in it }
                assertEquals(1, refused.size, env.logger.messages.toString())
                assertTrue(THREE.containsMatchIn(refused.single()), refused.single())
                assertNoKeys(env)
            }
        }

    @Test
    fun `keys that expire undeleted log one warning with their number`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env, life = 1.minutes)
                refuseOnRecovery(env, users, keys = THREE_KEYS)
                val from = env.logger.messages.size

                repeat(20) { step(5.seconds) }

                val expired = env.warnings(from)
                assertEquals(1, expired.size, env.logger.messages.toString())
                assertTrue(THREE.containsMatchIn(expired.single()), expired.single())
                assertNoKeys(env)
            }
        }

    @Test
    fun `when no undeleted key remains one INFO line is logged`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env)
                refuseOnRecovery(env, users, keys = THREE_KEYS, refusals = 3)
                val from = env.logger.messages.size

                repeat(4) { step(5.seconds) }

                THREE_KEYS.forEach { assertNull(env.l2.peek("app:users:$it"), "key deleted by a retry") }
                val after = env.logger.messages.drop(from)
                assertEquals(1, after.size, env.logger.messages.toString())
                assertTrue(after.single().startsWith("INFO"), after.single())
                assertNoKeys(env)
            }
        }

    private fun assertNoKeys(env: Env) {
        assertFalse(env.logger.text().contains("app:users"), env.logger.text())
        THREE_KEYS.forEach { assertFalse(env.logger.text().contains("$it"), env.logger.text()) }
    }

    // 3. A put or an invalidate that succeed take the key out.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a put that succeeds on an undeleted key takes it out of the set`(mode: RefusedMode) =
        runTest {
            val env = Env()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                refuseOnRecovery(env, users)
                val atSwitch = env.dels(1)
                step(5.seconds)
                assertEquals(atSwitch + 1, env.dels(1), "the key is being retried")

                users.put(1, UserDto("1", "put"))
                val from = env.l2.events.size

                assertEquals(UserDto("1", "put"), users.get(1))
                assertTrue("GET app:users:1" in env.l2.events.drop(from), "back to reading L2: ${env.l2.events.drop(from)}")
                repeat(4) { step(5.seconds) }
                assertEquals(atSwitch + 1, env.dels(1), "no more retries")
                assertEquals(UserDto("1", "put"), users.get(1), "no retry deleted the put value")
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `an invalidate that succeeds on an undeleted key takes it out of the set`(mode: RefusedMode) =
        runTest {
            val env = Env()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                refuseOnRecovery(env, users)
                val atSwitch = env.dels(1)
                step(5.seconds)
                assertEquals(atSwitch + 1, env.dels(1), "the key is being retried")

                env.refusals = 0
                users.invalidate(1)
                val afterInvalidate = env.dels(1)
                repeat(4) { step(5.seconds) }

                assertEquals(afterInvalidate, env.dels(1), "no more retries")
                val from = env.l2.events.size
                assertEquals(UserDto("1", "new"), users.get(1))
                assertTrue("GET app:users:1" in env.l2.events.drop(from), "back to reading L2")
            }
        }

    @Test
    fun `a put or an invalidate that Valkey refuses leaves the key undeleted`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env)
                refuseOnRecovery(env, users)
                env.l2.failAll(L2Op.SET, InMemoryL2Store.rejected())

                assertThrowsSuspend<SmartCacheException> { users.put(1, UserDto("1", "put")) }
                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }
                val after = env.dels(1)
                step(5.seconds)

                assertEquals(after + 1, env.dels(1), "still retried")
                assertEquals(UserDto("1", "new"), users.get(1))
            }
        }

    // The retry itself fails in another way.

    @Test
    fun `a retried DEL that gets no answer enters outage mode with the key pending and the next recovery deletes it`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env)
                refuseOnRecovery(env, users)
                env.refusals = 0
                env.l2.failAll(L2Op.DELETE)
                env.l2.failAll(L2Op.PROBE)

                step(5.seconds)

                assertTrue(caches.isInOutage(), "the retry got no answer: ${env.l2.events}")
                assertEquals(1, caches.pendingCount())
                env.l2.recover()
                step(5.seconds)
                assertFalse(caches.isInOutage())
                assertNull(env.l2.peek("app:users:1"))
            }
        }

    @Test
    fun `a notice refused after a retried DEL is logged and not retried`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env)
                refuseOnRecovery(env, users, refusals = 1)
                env.hub.publishFailure = InMemoryL2Store.rejected()
                val from = env.logger.messages.size

                step(5.seconds)
                assertNull(env.l2.peek("app:users:1"), "the retry deleted it: ${env.l2.events}")
                val attempts = env.l2.events.count { it.startsWith("DEL") || it.startsWith("PUBLISH") }
                repeat(4) { step(5.seconds) }

                assertEquals(attempts, env.l2.events.count { it.startsWith("DEL") || it.startsWith("PUBLISH") }, "nothing retried")
                assertEquals(1, env.warnings(from).count { "RequestException" in it }, env.logger.messages.toString())
            }
        }

    // 4. A new outage, the limit and close().

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a new outage moves the undeleted keys back to pending and the next recovery deletes them`(mode: RefusedMode) =
        runTest {
            val env = Env()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                refuseOnRecovery(env, users)
                env.refusals = 0
                env.l2.goDown()
                users.get(2)
                assertTrue(caches.isInOutage())
                assertEquals(1, caches.pendingCount(), "the undeleted key is pending again")

                env.l2.recover()
                step(5.seconds)

                assertFalse(caches.isInOutage())
                assertNull(env.l2.peek("app:users:1"), env.l2.events.toString())
                assertEquals(0, caches.pendingCount())
            }
        }

    @Test
    fun `the undeleted keys count in the limit of 100 000 pending keys`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env)
                refuseOnRecovery(env, users, keys = (1L..10L).toList())
                env.l2.goDown()
                users.get(500)
                assertTrue(caches.isInOutage())

                for (key in 1_000L until 1_000L + 99_995L) users.invalidate(key)

                assertEquals(100_000, caches.pendingCount())
                assertEquals(1, env.warnings().count { "100000" in it }, "one overflow warning")
            }
        }

    @Test
    fun `close with undeleted keys warns with their number and stops the retries`() =
        runTest {
            val env = Env()
            val caches = open(env)
            caches.use {
                val users = caches.users(env)
                refuseOnRecovery(env, users, keys = THREE_KEYS)
                val from = env.logger.messages.size
                val dels = env.l2.events.count { it.startsWith("DEL") }

                caches.close()
                repeat(4) { step(5.seconds) }

                val closing = env.warnings(from)
                assertEquals(1, closing.size, env.logger.messages.toString())
                assertTrue(THREE.containsMatchIn(closing.single()), closing.single())
                assertEquals(dels, env.l2.events.count { it.startsWith("DEL") }, "no retry after close")
                assertNoKeys(env)
            }
        }

    // 5. While undeleted, the key does not touch L2.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a get of an undeleted key neither reads nor writes L2 and other keys behave normally`(mode: RefusedMode) =
        runTest {
            val env = Env()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                refuseOnRecovery(env, users)
                val calls = env.source.calls
                val from = env.l2.events.size

                repeat(3) { assertEquals(UserDto("1", "new"), users.get(1)) }

                assertEquals(emptyList<String>(), env.l2.events.drop(from), "no GET or SET of the undeleted key")
                val expected = if (mode == RefusedMode.REMOTE) 3 else 1
                assertEquals(calls + expected, env.source.calls, "from memory when there is outageTtl, else from the source")

                users.get(2)
                assertEquals(listOf("GET app:users:2", "SET-NX app:users:2"), env.l2.events.drop(from))
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE_WITH_OUTAGE_TTL"])
    internal fun `the value of an undeleted key stays in memory only for outageTtl`(mode: RefusedMode) =
        runTest {
            val env = Env()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                refuseOnRecovery(env, users)
                users.get(1)
                val calls = env.source.calls
                env.version = "newer"

                step(9.seconds)
                assertEquals(UserDto("1", "new"), users.get(1), "within outageTtl")
                assertEquals(calls, env.source.calls)
                step(2.seconds)
                assertEquals(UserDto("1", "newer"), users.get(1), "outageTtl (10 s) passed")
                assertEquals(calls + 1, env.source.calls)
            }
        }

    // 6. A load under way when the retry succeeds.

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE_WITH_OUTAGE_TTL"])
    internal fun `a load waiting in the source when the retried DEL succeeds leaves no older value in memory`(mode: RefusedMode) =
        runTest {
            val env = Env()
            val gate = Gate()
            var hold = false
            val checkpoints =
                Checkpoints(
                    afterSource = {
                        if (hold) {
                            hold = false
                            gate.pass()
                        }
                    },
                )
            open(env, mode, checkpoints).use { caches ->
                val users = caches.users(env, mode)
                refuseOnRecovery(env, users)
                hold = true
                val from = env.l2.events.size
                val loading = async { runCatching { users.get(1) } }
                try {
                    runCurrent()
                    assertTrue(gate.reached.isCompleted, "the load of the undeleted key did not ask the source")
                    env.version = "newer"
                    env.refusals = 0
                    step(5.seconds)
                    assertNull(env.l2.peek("app:users:1"), "the retried DEL succeeded: ${env.l2.events}")

                    gate.release.complete(Unit)
                    runCurrent()

                    assertEquals(UserDto("1", "new"), loading.await().getOrThrow())
                    assertEquals(0L, caches.localEntryCount("users"), "the late load kept its value in memory")
                    assertTrue(
                        env.l2.events
                            .drop(from)
                            .none { it.startsWith("SET") },
                        "and wrote nothing: ${env.l2.events}",
                    )
                    assertEquals(UserDto("1", "newer"), users.get(1))
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    // 7. Guards: nothing changes outside the recovery.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a refused DEL in normal mode is thrown to the caller and nothing is retried`(mode: RefusedMode) =
        runTest {
            val env = Env()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                users.get(1)
                env.refusals = Int.MAX_VALUE

                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }
                repeat(6) { step(5.seconds) }

                assertFalse(caches.isInOutage())
                assertEquals(1, env.dels(1))
                val from = env.l2.events.size
                users.get(1)
                assertTrue("GET app:users:1" in env.l2.events.drop(from), "the key is not set apart")
            }
        }

    @Test
    fun `a refused notice with an accepted DEL during the recovery is logged and not retried`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env)
                env.hub.publishFailure = InMemoryL2Store.rejected()
                refuseOnRecovery(env, users, refusals = 0)
                repeat(6) { step(5.seconds) }

                assertFalse(caches.isInOutage())
                assertNull(env.l2.peek("app:users:1"))
                assertEquals(1, env.l2.events.count { it.startsWith("PUBLISH") }, env.l2.events.toString())
                assertEquals(2, env.dels(1), "the one without answer and the one of the recovery")
                assertEquals(1, env.warnings().count { "RequestException" in it }, env.logger.messages.toString())
                val from = env.l2.events.size
                users.get(1)
                assertTrue("GET app:users:1" in env.l2.events.drop(from))
            }
        }

    // 8. Races between the retries, the recovery and the orders of the callers.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a key refused again in the same recovery is kept until the ttl after its last refusal`(mode: RefusedMode) =
        runTest {
            val env = Env()
            val gate = Gate()
            var hold = true
            val checkpoints =
                Checkpoints(
                    beforeRecoveryStep = { current ->
                        if (current == RecoveryStep.BUMP_MARKS && hold) {
                            hold = false
                            gate.pass()
                        }
                    },
                )
            open(env, mode, checkpoints).use { caches ->
                val users = caches.users(env, mode, life = 1.minutes)
                // The first refusal is at 5 s, and the recovery stays before its step 2.
                refuseOnRecovery(env, users)
                assertTrue(gate.reached.isCompleted, "the recovery is held")
                assertTrue(caches.isInOutage())

                step(30.seconds)
                users.invalidate(1)
                val dels = env.dels(1)
                gate.release.complete(Unit)
                runCurrent()
                // The second refusal, and the return to normal mode, are at 35 s.
                assertEquals(dels + 1, env.dels(1), "deleted again, and refused: ${env.l2.events}")
                assertFalse(caches.isInOutage())

                assertKeptUntilTtlAfterRefusal(env, users, firstExpiry = 30.seconds, lastExpiry = 30.seconds)
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a key refused again after a new outage is kept until the ttl after its last refusal`(mode: RefusedMode) =
        runTest {
            val env = Env()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode, life = 1.minutes)
                // The first refusal is at 5 s.
                refuseOnRecovery(env, users)
                step(30.seconds)
                env.l2.goDown()
                users.get(2)
                assertTrue(caches.isInOutage())
                env.l2.recover()
                // The second one is at 40 s.
                step(5.seconds)
                assertFalse(caches.isInOutage())

                assertKeptUntilTtlAfterRefusal(env, users, firstExpiry = 25.seconds, lastExpiry = 35.seconds)
            }
        }

    /**
     * With a `ttl` of 1 minute: after [firstExpiry], when the `ttl` since the first refusal has passed, key 1 still does
     * not read L2; after [lastExpiry] more, when the `ttl` since the last one has, it does.
     */
    private suspend fun TestScope.assertKeptUntilTtlAfterRefusal(
        env: Env,
        users: SmartCache<Long, UserDto>,
        firstExpiry: Duration,
        lastExpiry: Duration,
    ) {
        step(firstExpiry)
        var from = env.l2.events.size
        assertEquals(UserDto("1", "new"), users.get(1))
        assertFalse(
            "GET app:users:1" in env.l2.events.drop(from),
            "the ttl since the first refusal passed, not since the last one: ${env.l2.events.drop(from)}",
        )

        step(lastExpiry)
        from = env.l2.events.size
        users.get(1)
        assertTrue("GET app:users:1" in env.l2.events.drop(from), "the ttl since the last refusal passed")
    }

    @Test
    fun `a DEL given before the refusal and finishing after it does not take the key out of the set`() =
        runTest {
            val env = Env()
            val gate = Gate()
            var hold = false
            env.l2.afterOp = { op, _ ->
                if (op == L2Op.DELETE && hold) {
                    hold = false
                    gate.pass()
                }
            }
            open(env).use { caches ->
                val users = caches.users(env)
                users.get(1)
                val old = env.l2.peek("app:users:1")!!
                hold = true
                val early = async { runCatching { users.invalidate(1) } }
                try {
                    runCurrent()
                    assertTrue(gate.reached.isCompleted, "the DEL was applied and has not returned")
                    // Another instance loads the old value again, and the outage and the refusal come after.
                    env.l2.seed("app:users:1", old)
                    env.version = "new"
                    env.l2.goDown()
                    users.invalidate(1)
                    env.refusals = Int.MAX_VALUE
                    env.l2.recover()
                    step(5.seconds)
                    assertFalse(caches.isInOutage())

                    gate.release.complete(Unit)
                    runCurrent()
                    early.await().getOrThrow()

                    val from = env.l2.events.size
                    assertEquals(UserDto("1", "new"), users.get(1), "the old value of L2 is not served")
                    assertFalse("GET app:users:1" in env.l2.events.drop(from), "still set apart")
                    val dels = env.dels(1)
                    step(5.seconds)
                    assertEquals(dels + 1, env.dels(1), "and still retried")
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    @Test
    fun `an outage that starts while the notice of a retry is being published does not lose it`() =
        runTest {
            val env = Env()
            val gate = Gate()
            var hold = false
            val real = env.hub.bus()
            val bus =
                object : InvalidationBus by real {
                    override suspend fun publish(message: String) {
                        if (hold) {
                            hold = false
                            gate.pass()
                            throw InMemoryL2Store.unavailable()
                        }
                        real.publish(message)
                    }
                }
            tieredCaches(env.l2, bus, logger = env.logger).use { caches ->
                val users = caches.users(env)
                refuseOnRecovery(env, users, refusals = 1)
                hold = true
                step(5.seconds)
                try {
                    assertTrue(gate.reached.isCompleted, "the notice of the retry is being published")
                    env.l2.goDown()
                    users.get(2)
                    assertTrue(caches.isInOutage())

                    gate.release.complete(Unit)
                    runCurrent()
                    assertEquals(1, caches.pendingCount(), "the key of the notice is pending")

                    val published = env.hub.published.size
                    env.l2.recover()
                    step(5.seconds)
                    assertFalse(caches.isInOutage())
                    assertEquals(published + 1, env.hub.published.size, "the recovery published its notice")
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    @Test
    fun `a notice of a retry that gets no answer enters outage mode and the recovery publishes it`() =
        runTest {
            val env = Env()
            open(env).use { caches ->
                val users = caches.users(env)
                refuseOnRecovery(env, users, refusals = 1)
                env.hub.publishFailure = InMemoryL2Store.unavailable()

                step(5.seconds)

                assertTrue(caches.isInOutage(), env.l2.events.toString())
                assertEquals(1, caches.pendingCount())
                env.hub.publishFailure = null
                val published = env.hub.published.size
                step(5.seconds)
                assertFalse(caches.isInOutage())
                assertEquals(published + 1, env.hub.published.size, "the recovery published its notice")
            }
        }

    @Test
    fun `keys changed while a recovery holds undeleted keys share the limit of 100 000 with them`() =
        runTest {
            val env = Env()
            val gate = Gate()
            val checkpoints =
                Checkpoints(beforeRecoveryStep = { if (it == RecoveryStep.BUMP_MARKS) gate.pass() })
            open(env, checkpoints = checkpoints).use { caches ->
                val users = caches.users(env)
                // The ten DELs are refused, and the recovery stays before its step 2, still in outage mode.
                refuseOnRecovery(env, users, keys = (1L..10L).toList())
                assertTrue(gate.reached.isCompleted)
                assertTrue(caches.isInOutage())
                assertEquals(0, caches.pendingCount(), "all ten are undeleted")

                for (key in 1_000L until 1_000L + 99_995L) users.invalidate(key)

                assertEquals(99_990, caches.pendingCount())
                assertEquals(1, env.warnings().count { "100000" in it }, "one overflow warning")
            }
        }

    @Test
    fun `a recovery that fails after a refused DEL sends that DEL again in the next one`() =
        runTest {
            val env = Env()
            var refuse = false
            var silent = false
            env.l2.hook = { op, key ->
                if (op == L2Op.DELETE) {
                    if (refuse && key == "app:users:1") throw InMemoryL2Store.rejected()
                    if (silent && key == "app:users:2") throw InMemoryL2Store.unavailable()
                }
            }
            open(env).use { caches ->
                val users = caches.users(env)
                users.get(1)
                users.get(2)
                env.l2.goDown()
                users.invalidate(1)
                users.invalidate(2)
                refuse = true
                silent = true
                env.l2.recover()
                val dels = env.dels(1)

                step(5.seconds)

                assertEquals(dels + 1, env.dels(1), "refused before the recovery failed: ${env.l2.events}")
                assertTrue(caches.isInOutage())
                assertEquals(2, caches.pendingCount(), "the refused key is pending again")
                refuse = false
                silent = false
                step(5.seconds)
                assertFalse(caches.isInOutage())
                assertEquals(dels + 2, env.dels(1), env.l2.events.toString())
                assertNull(env.l2.peek("app:users:1"))
                assertNull(env.l2.peek("app:users:2"))
            }
        }

    private companion object {
        /** Long enough not to be found by chance in a log line. */
        val THREE_KEYS = listOf(987_001L, 987_002L, 987_003L)
        val THREE = Regex("\\b3\\b")
    }
}
