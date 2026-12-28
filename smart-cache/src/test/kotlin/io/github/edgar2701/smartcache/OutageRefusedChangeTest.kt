// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.InvalidationBus
import io.github.edgar2701.smartcache.internal.L2Store
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * §3.2, a `DEL` (`invalidate`, `write`) or a `SET` (`put`) that Valkey refuses in normal mode (task 10.4.1), with test
 * doubles and virtual time: the caller gets the error and the key is left undeleted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OutageRefusedChangeTest {
    /** The order that Valkey refuses. */
    internal enum class Change { INVALIDATE, PUT }

    /**
     * L2 holds the old value of [key], the source changes, and Valkey refuses the order of [change]. The caller gets the
     * error.
     */
    private suspend fun refuseChange(
        env: RefusedEnv,
        users: SmartCache<Long, UserDto>,
        change: Change,
        key: Long = 1L,
    ) {
        users.get(key)
        assertTrue(env.l2.peek("app:users:$key") != null, "L2 holds the old value of $key")
        env.version = "new"
        val error =
            if (change == Change.INVALIDATE) {
                env.refusals = 1
                assertThrowsSuspend<SmartCacheException> { users.invalidate(key) }
            } else {
                env.setRefusals = 1
                assertThrowsSuspend<SmartCacheException> { users.put(key, UserDto("$key", "put")) }
            }
        assertEquals(SmartCacheException::class.java, error.javaClass)
    }

    private fun RefusedEnv.assertSetApart(
        from: Int,
        key: Long = 1L,
    ) {
        val touched = l2.events.drop(from).filter { it.endsWith(" app:users:$key") && !it.startsWith("DEL") }
        assertEquals(emptyList<String>(), touched, "the undeleted key is neither read from nor written to L2")
    }

    private suspend fun assertReadsL2(
        env: RefusedEnv,
        users: SmartCache<Long, UserDto>,
        key: Long = 1L,
        why: String,
    ) {
        val from = env.l2.events.size
        users.get(key)
        assertTrue("GET app:users:$key" in env.l2.events.drop(from), "$why: ${env.l2.events.drop(from)}")
    }

    // 1. A refused DEL and a refused SET of a put leave the key undeleted.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `after a refused invalidate a get asks the source and does not read L2`(mode: RefusedMode) =
        runTest { getAfterRefusal(mode, Change.INVALIDATE) }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `after a refused put a get asks the source and does not read L2`(mode: RefusedMode) =
        runTest { getAfterRefusal(mode, Change.PUT) }

    private suspend fun TestScope.getAfterRefusal(
        mode: RefusedMode,
        change: Change,
    ) {
        val env = RefusedEnv()
        open(env, mode).use { caches ->
            val users = caches.users(env, mode)
            refuseChange(env, users, change)

            assertFalse(caches.isInOutage(), "a refused change is not outage mode")
            assertEquals(0, caches.pendingCount())
            val published = if (mode == RefusedMode.TIERED) 1 else 0
            assertEquals(published, env.hub.published.size, "the notice is published anyway")
            val from = env.l2.events.size
            assertEquals(UserDto("1", "new"), users.get(1), "the value of the source, not the old one of L2")
            env.assertSetApart(from)
        }
    }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `the first retry of a refused change is 5 s after it and the next ones every 5 s`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                users.get(1)
                env.refusals = Int.MAX_VALUE
                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }

                step(5.seconds - 1.milliseconds)
                assertEquals(1, env.dels(1), "not before 5 s")
                step(1.milliseconds)
                assertEquals(2, env.dels(1), "first retry")
                step(5.seconds - 1.milliseconds)
                assertEquals(2, env.dels(1))
                step(1.milliseconds)
                assertEquals(3, env.dels(1), "second retry")
                assertFalse(caches.isInOutage())
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a refused change does not empty the memory of other keys`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                users.get(2)
                // Key 3 is undeleted, so that in `remote` with `outageTtl` its value is in memory too.
                refuseChange(env, users, Change.INVALIDATE, key = 3)
                users.get(3)
                refuseChange(env, users, Change.PUT, key = 1)
                val calls = env.source.calls
                val entries = caches.localEntryCount("users")

                assertEquals("old", users.get(2)?.name)
                users.get(3)

                assertFalse(caches.isInOutage())
                val expected = if (mode == RefusedMode.REMOTE) calls + 1 else calls
                assertEquals(expected, env.source.calls, "key 2 is in L2 or L1, and key 3 in memory if there is one")
                assertEquals(entries, caches.localEntryCount("users"))
            }
        }

    // 2. A retry that succeeds.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a retry after a refused invalidate deletes the key and publishes the notice`(mode: RefusedMode) =
        runTest { retrySucceeds(mode, Change.INVALIDATE) }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a retry after a refused put deletes the key and publishes the notice`(mode: RefusedMode) =
        runTest { retrySucceeds(mode, Change.PUT) }

    private suspend fun TestScope.retrySucceeds(
        mode: RefusedMode,
        change: Change,
    ) {
        val env = RefusedEnv()
        open(env, mode).use { caches ->
            val users = caches.users(env, mode)
            val other = if (mode == RefusedMode.TIERED) open(env, mode) else null
            try {
                val onOther = other?.users(env, mode)
                refuseChange(env, users, change)
                users.get(1)
                // It reads the old value of L2 into its memory.
                onOther?.get(1)
                val from = env.l2.events.size
                val logged = env.logger.messages.size

                step(5.seconds)

                assertNull(env.l2.peek("app:users:1"), "the retry deleted it: ${env.l2.events}")
                val expected = listOf("DEL app:users:1") + if (mode == RefusedMode.TIERED) listOf("PUBLISH app:inv") else emptyList()
                assertEquals(expected, env.l2.events.drop(from), "the retry, and then its notice")
                val lines = env.logger.messages.drop(logged)
                assertEquals(1, lines.count { it.startsWith("INFO") }, "the last undeleted key is gone: $lines")
                if (onOther != null) assertEquals(UserDto("1", "new"), onOther.get(1), "the notice reached the other instance")
                assertEquals(UserDto("1", "new"), users.get(1))
                repeat(4) { step(5.seconds) }
                assertEquals(
                    1,
                    env.l2.events
                        .drop(from)
                        .count { it == "DEL app:users:1" },
                    "no more retries",
                )
            } finally {
                other?.close()
            }
        }
    }

    // 3. A later order of the key that succeeds settles it.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a later put that succeeds settles a refused invalidate`(mode: RefusedMode) =
        runTest { laterOrderSettles(mode, refused = Change.INVALIDATE, later = Change.PUT) }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a later invalidate that succeeds settles a refused put`(mode: RefusedMode) =
        runTest { laterOrderSettles(mode, refused = Change.PUT, later = Change.INVALIDATE) }

    private suspend fun TestScope.laterOrderSettles(
        mode: RefusedMode,
        refused: Change,
        later: Change,
    ) {
        val env = RefusedEnv()
        open(env, mode).use { caches ->
            val users = caches.users(env, mode)
            refuseChange(env, users, refused)
            step(5.seconds - 1.milliseconds)
            val from = env.l2.events.size
            assertEquals(UserDto("1", "new"), users.get(1))
            env.assertSetApart(from)

            if (later == Change.PUT) users.put(1, UserDto("1", "later")) else users.invalidate(1)
            val dels = env.dels(1)
            repeat(4) { step(5.seconds) }

            assertEquals(dels, env.dels(1), "no retry once settled")
            assertReadsL2(env, users, why = "back to reading L2")
        }
    }

    // 4. The key expires with the ttl of its cache, counted from the last refusal.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a key refused always is retried until the ttl of its cache passes, refused retries not counting`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode, life = 1.minutes)
                users.get(1)
                env.refusals = Int.MAX_VALUE
                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }

                step(55.seconds)
                val from = env.l2.events.size
                users.get(1)
                env.assertSetApart(from)
                assertEquals(12, env.dels(1), "the one of the caller and 11 rounds")

                step(10.seconds)
                val atExpiry = env.dels(1)
                repeat(6) { step(5.seconds) }
                assertEquals(atExpiry, env.dels(1), "no retry after the ttl")
                assertReadsL2(env, users, why = "the ttl of the refusal passed")
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a change refused again is kept until the ttl after that last refusal`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode, life = 1.minutes)
                users.get(1)
                env.refusals = Int.MAX_VALUE
                env.setRefusals = Int.MAX_VALUE
                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }
                step(30.seconds)
                assertThrowsSuspend<SmartCacheException> { users.put(1, UserDto("1", "put")) }

                // At 65 s: the ttl since the first refusal passed, not since the second.
                step(35.seconds)
                val from = env.l2.events.size
                users.get(1)
                env.assertSetApart(from)

                // At 100 s.
                step(35.seconds)
                env.setRefusals = 0
                assertReadsL2(env, users, why = "the ttl of the last refusal passed")
            }
        }

    // 5. A refusal that arrives in outage mode leaves the key pending.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `an invalidate refused once the instance is in outage mode leaves the key pending`(mode: RefusedMode) =
        runTest { refusedInOutage(mode, Change.INVALIDATE) }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a put refused once the instance is in outage mode leaves the key pending`(mode: RefusedMode) =
        runTest { refusedInOutage(mode, Change.PUT) }

    private suspend fun TestScope.refusedInOutage(
        mode: RefusedMode,
        change: Change,
    ) {
        val env = RefusedEnv()
        val gate = Gate()
        var hold = false
        val held = if (change == Change.INVALIDATE) L2Op.DELETE else L2Op.SET
        env.l2.hook = { op, _ ->
            if (op == held && hold) {
                hold = false
                gate.pass()
                throw InMemoryL2Store.rejected()
            }
        }
        open(env, mode).use { caches ->
            val users = caches.users(env, mode)
            users.get(1)
            env.version = "new"
            hold = true
            val changing =
                async {
                    runCatching {
                        if (change == Change.INVALIDATE) users.invalidate(1) else users.put(1, UserDto("1", "put"))
                    }
                }
            try {
                runCurrent()
                assertTrue(gate.reached.isCompleted, "the order is under way")
                env.l2.goDown()
                users.get(2)
                assertTrue(caches.isInOutage())

                gate.release.complete(Unit)
                runCurrent()

                assertTrue(changing.await().exceptionOrNull() is SmartCacheException, "the caller gets the error")
                assertEquals(1, caches.pendingCount(), "the refused key is pending")
                env.l2.recover()
                step(5.seconds)
                assertFalse(caches.isInOutage())
                assertNull(env.l2.peek("app:users:1"), "the recovery deleted it: ${env.l2.events}")
            } finally {
                gate.release.complete(Unit)
            }
        }
    }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a later outage makes a key refused in normal mode pending and the recovery deletes it`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                refuseChange(env, users, Change.INVALIDATE)
                env.l2.goDown()
                users.get(2)
                assertTrue(caches.isInOutage())
                assertEquals(1, caches.pendingCount())

                env.l2.recover()
                step(5.seconds)

                assertNull(env.l2.peek("app:users:1"), env.l2.events.toString())
                assertEquals(0, caches.pendingCount())
            }
        }

    // 6. A new refusal after the set became empty starts the retries again, and one loop only.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a refusal while the old loop still waits after the set became empty is retried once per round`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                refuseChange(env, users, Change.INVALIDATE)
                step(2.seconds)
                users.put(1, UserDto("1", "settles"))
                env.refusals = Int.MAX_VALUE
                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }

                assertOneRetryPerRound(env, listOf(1L))
                assertEquals(2, env.warnings().size, "one line each time the retries start from an empty set")
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a refusal after the old loop ended starts the retries again`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                refuseChange(env, users, Change.INVALIDATE)
                repeat(6) { step(5.seconds) }
                assertNull(env.l2.peek("app:users:1"), "the first retry deleted it")
                env.refusals = Int.MAX_VALUE
                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }

                assertOneRetryPerRound(env, listOf(1L))
                assertEquals(2, env.warnings().size, "one line each time the retries start from an empty set")
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a refusal while the retries are running does not start a second loop`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                env.refusals = Int.MAX_VALUE
                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }
                step(2.seconds)
                assertThrowsSuspend<SmartCacheException> { users.invalidate(2) }

                assertOneRetryPerRound(env, listOf(1L, 2L))
                assertEquals(1, env.warnings().size, env.logger.messages.toString())
            }
        }

    /** In each of the next four windows of 5 s there is exactly one `DEL` of each of [keys]. */
    private fun TestScope.assertOneRetryPerRound(
        env: RefusedEnv,
        keys: List<Long>,
    ) {
        repeat(4) { round ->
            val before = keys.map(env::dels)
            step(5.seconds)
            assertEquals(before.map { it + 1 }, keys.map(env::dels), "one DEL of each key in window ${round + 1}")
        }
    }

    // 7. write.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a write whose block completed and whose DEL is refused fails and leaves the key undeleted`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                users.get(1)
                env.refusals = 1

                assertThrowsSuspend<InvalidationFailedException> { users.write(1) { env.version = "new" } }

                assertFalse(caches.isInOutage())
                val from = env.l2.events.size
                assertEquals(UserDto("1", "new"), users.get(1))
                env.assertSetApart(from)
                step(5.seconds)
                assertNull(env.l2.peek("app:users:1"), "retried: ${env.l2.events}")
            }
        }

    @Test
    fun `a write whose block failed and whose DEL is refused gives the error of the block and leaves the key undeleted`() =
        runTest {
            val env = RefusedEnv()
            open(env).use { caches ->
                val users = caches.users(env)
                users.get(1)
                env.refusals = 1

                val error = assertThrowsSuspend<IllegalStateException> { users.write(1) { error("block") } }

                assertTrue(error.suppressed.single() is SmartCacheException)
                step(5.seconds)
                assertNull(env.l2.peek("app:users:1"), "retried: ${env.l2.events}")
            }
        }

    // 8. A caller cancelled before the refusal arrives.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `an invalidate whose caller is cancelled before the refusal still leaves the key undeleted`(mode: RefusedMode) =
        runTest { cancelledBeforeRefusal(mode, Change.INVALIDATE) }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a put whose caller is cancelled before the refusal still leaves the key undeleted`(mode: RefusedMode) =
        runTest { cancelledBeforeRefusal(mode, Change.PUT) }

    private suspend fun TestScope.cancelledBeforeRefusal(
        mode: RefusedMode,
        change: Change,
    ) {
        val env = RefusedEnv()
        val gate = Gate()
        var hold = false
        val held = if (change == Change.INVALIDATE) L2Op.DELETE else L2Op.SET
        env.l2.hook = { op, _ ->
            if (op == held && hold) {
                hold = false
                gate.pass()
                throw InMemoryL2Store.rejected()
            }
        }
        open(env, mode).use { caches ->
            val users = caches.users(env, mode)
            users.get(1)
            env.version = "new"
            hold = true
            val caller =
                launch { if (change == Change.INVALIDATE) users.invalidate(1) else users.put(1, UserDto("1", "put")) }
            try {
                runCurrent()
                assertTrue(gate.reached.isCompleted, "the order is under way")
                caller.cancel()
                runCurrent()
                assertTrue(caller.isCompleted, "the caller stopped waiting")

                gate.release.complete(Unit)
                runCurrent()

                val from = env.l2.events.size
                assertEquals(UserDto("1", "new"), users.get(1))
                env.assertSetApart(from)
                step(5.seconds)
                assertNull(env.l2.peek("app:users:1"), "retried: ${env.l2.events}")
            } finally {
                gate.release.complete(Unit)
            }
        }
    }

    // 9. Loads and reads around the refusal.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a load that was reading the old value from L2 when the refusal arrives leaves nothing in memory`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            val delGate = Gate()
            val getGate = Gate()
            var holdDel = false
            var holdGet = false
            env.l2.hook = { op, _ ->
                if (op == L2Op.DELETE && holdDel) {
                    holdDel = false
                    delGate.pass()
                    throw InMemoryL2Store.rejected()
                }
            }
            env.l2.afterOp = { op, _ ->
                if (op == L2Op.GET && holdGet) {
                    holdGet = false
                    getGate.pass()
                }
            }
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                users.get(1)
                // Without L1 the load below goes to L2, in every mode.
                caches.dropLocal(env, users)
                env.version = "new"
                holdDel = true
                val invalidating = async { runCatching { users.invalidate(1) } }
                try {
                    runCurrent()
                    assertTrue(delGate.reached.isCompleted)
                    holdGet = true
                    val loading = async { runCatching { users.get(1) } }
                    runCurrent()
                    assertTrue(getGate.reached.isCompleted, "the load read the old value and has not returned")

                    delGate.release.complete(Unit)
                    runCurrent()
                    assertTrue(invalidating.await().exceptionOrNull() is SmartCacheException)
                    getGate.release.complete(Unit)
                    runCurrent()
                    loading.await().getOrThrow()

                    assertEquals(0L, caches.localEntryCount("users"), "the old value is not in memory")
                    assertEquals(UserDto("1", "new"), users.get(1))
                } finally {
                    delGate.release.complete(Unit)
                    getGate.release.complete(Unit)
                }
            }
        }

    /** A notice of another instance for key 1: in `tiered` its L1 entry goes away; `remote` has nothing to drop. */
    private fun SmartCaches.dropLocal(
        env: RefusedEnv,
        users: SmartCache<Long, UserDto>,
    ) {
        env.hub.inject("app:inv", "other\nusers\n1")
        assertEquals(0L, localEntryCount("users"), "nothing of $users in memory")
    }

    @Test
    fun `a get while the notice of a refused invalidate is published does not leave the old value in L1`() =
        runTest {
            val env = RefusedEnv()
            val gate = Gate()
            var hold = false
            val real = env.hub.bus()
            val bus =
                object : InvalidationBus by real {
                    override suspend fun publish(message: String) {
                        if (hold) {
                            hold = false
                            gate.pass()
                        }
                        real.publish(message)
                    }
                }
            tieredCaches(env.l2, bus, logger = env.logger).use { caches ->
                val users = caches.users(env)
                users.get(1)
                env.version = "new"
                env.refusals = 1
                hold = true
                val invalidating = async { runCatching { users.invalidate(1) } }
                try {
                    runCurrent()
                    assertTrue(gate.reached.isCompleted, "the notice is being published")
                    users.get(1)
                    gate.release.complete(Unit)
                    runCurrent()
                    assertTrue(invalidating.await().exceptionOrNull() is SmartCacheException)

                    assertEquals(UserDto("1", "new"), users.get(1), "the instance that made the change does not serve it")
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    @Test
    fun `a refused GET or SET of a load leaves no key undeleted`() =
        runTest {
            val env = RefusedEnv()
            open(env).use { caches ->
                val users = caches.users(env)
                env.setRefusals = 1
                users.get(1)
                env.l2.failAll(L2Op.GET, InMemoryL2Store.rejected())
                users.get(2)
                env.l2.stopFailing(L2Op.GET)

                repeat(4) { step(5.seconds) }

                assertEquals(0, env.dels(1) + env.dels(2), "nothing to delete")
                assertReadsL2(env, users, why = "a load is not a change")
            }
        }

    // 10. close() and the log.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `close counts the keys of refused changes in its warning and stops the retries`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            val caches = open(env, mode)
            caches.use {
                val users = caches.users(env, mode)
                env.refusals = Int.MAX_VALUE
                env.setRefusals = Int.MAX_VALUE
                assertThrowsSuspend<SmartCacheException> { users.invalidate(987_001) }
                assertThrowsSuspend<SmartCacheException> { users.put(987_002, UserDto("987002", "put")) }
                assertThrowsSuspend<InvalidationFailedException> { users.write(987_003) { } }
                val from = env.logger.messages.size
                val dels = env.l2.events.count { it.startsWith("DEL") }

                caches.close()
                repeat(4) { step(5.seconds) }

                val closing = env.warnings(from)
                assertEquals(1, closing.size, env.logger.messages.toString())
                assertTrue(Regex("\\b3\\b").containsMatchIn(closing.single()), closing.single())
                assertEquals(dels, env.l2.events.count { it.startsWith("DEL") }, "no retry after close")
                assertFalse("9870" in env.logger.text(), env.logger.text())
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `many refused changes log one WARNING with the class name and no key or value`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode)
                env.version = "secret-source"
                env.refusals = Int.MAX_VALUE
                env.setRefusals = Int.MAX_VALUE
                assertThrowsSuspend<SmartCacheException> { users.invalidate(987_001) }
                assertThrowsSuspend<SmartCacheException> { users.put(987_002, UserDto("987002", "secret-put")) }
                assertThrowsSuspend<InvalidationFailedException> { users.write(987_003, 987_004) { } }
                repeat(4) { step(5.seconds) }

                val warnings = env.warnings()
                assertEquals(1, warnings.size, env.logger.messages.toString())
                assertTrue("RequestException" in warnings.single(), warnings.single())
                for (secret in listOf("app:users", "9870", "secret-")) {
                    assertFalse(secret in env.logger.text(), env.logger.text())
                }
            }
        }

    // 11. A retry does not forget what was refused after it, and the overflow warning starts again with an empty set.

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a retry accepted by Valkey does not forget a change of the key refused after it`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            val gate = Gate()
            var old: ByteArray? = null
            var deletes = 0
            env.l2.hook = { op, key ->
                if (op == L2Op.DELETE) {
                    when (++deletes) {
                        1 -> {
                            throw InMemoryL2Store.rejected()
                        }

                        // The retry, which Valkey accepts.
                        2 -> {
                            gate.pass()
                        }

                        // The change behind it: another instance stored the old value again, and it is refused.
                        3 -> {
                            env.l2.seed(key, checkNotNull(old))
                            throw InMemoryL2Store.rejected()
                        }
                    }
                }
            }
            // One uncompleted write per key: the DEL of the second invalidate waits behind the one of the retry.
            val l2 = LimitedL2Store(env.l2)
            val caches =
                if (mode == RefusedMode.TIERED) {
                    tieredCaches(l2, env.hub.bus(), logger = env.logger)
                } else {
                    remoteCaches(l2, logger = env.logger)
                }
            caches.use {
                val users = caches.users(env, mode)
                users.get(1)
                old = env.l2.peek("app:users:1")
                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }
                try {
                    step(5.seconds)
                    assertTrue(gate.reached.isCompleted, "the retry is under way")
                    env.version = "new"
                    val invalidating = async { runCatching { users.invalidate(1) } }
                    runCurrent()
                    assertEquals(2, deletes, "the DEL of the second invalidate waits behind the retry")

                    gate.release.complete(Unit)
                    runCurrent()

                    assertTrue(invalidating.await().exceptionOrNull() is SmartCacheException, "the caller gets the error")
                    assertEquals(3, deletes)
                    assertEquals(UserDto("1", "new"), users.get(1), "the refused key is not read from L2")

                    step(5.seconds)
                    assertEquals(4, deletes, "the refused change is retried in a later round")
                    assertNull(env.l2.peek("app:users:1"), "that retry removed the old value")
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    /** Refuses every `DEL` while [refusing], and records nothing: for the tests with more keys than the limit. */
    private class RefusingDeletes(
        private val inner: InMemoryL2Store,
    ) : L2Store by inner {
        var refusing = true

        override suspend fun delete(key: String) {
            if (refusing) throw InMemoryL2Store.rejected()
        }
    }

    /** One key more than the limit, all of them refused: the set overflows. */
    private suspend fun overflow(users: SmartCache<Long, UserDto>) {
        var refused = 0
        for (key in 0L..100_000L) {
            if (runCatching { users.invalidate(key) }.exceptionOrNull() is SmartCacheException) refused++
        }
        assertEquals(100_001, refused)
    }

    private fun RefusedEnv.overflowWarnings(): Int = warnings().count { "changed keys are waiting to be deleted from Valkey" in it }

    @Test
    fun `the overflow warning is logged again after the ttl of every undeleted key passed`() =
        runTest {
            val env = RefusedEnv()
            val l2 = RefusingDeletes(env.l2)
            remoteCaches(l2, logger = env.logger).use { caches ->
                // The ttl passes before the first retry round, which so has nothing to send.
                val users = caches.users(env, RefusedMode.REMOTE, life = 1.seconds)
                overflow(users)
                assertEquals(1, env.overflowWarnings(), "one overflow warning")

                step(5.seconds)
                assertEquals(1, env.warnings().count { "The ttl of 100000 keys passed" in it }, "the set is empty")
                assertFalse(caches.isInOutage())

                overflow(users)
                assertEquals(2, env.overflowWarnings(), "the set overflowed again after it was empty")
            }
        }

    @Test
    fun `the overflow warning is logged again after successes settled every undeleted key`() =
        runTest {
            val env = RefusedEnv()
            val l2 = RefusingDeletes(env.l2)
            remoteCaches(l2, logger = env.logger).use { caches ->
                val users = caches.users(env, RefusedMode.REMOTE)
                overflow(users)
                assertEquals(1, env.overflowWarnings(), "one overflow warning")

                l2.refusing = false
                for (key in 0L until 100_000L) users.invalidate(key)
                assertEquals(1, env.logger.messages.count { "No key is left undeleted" in it }, "the set is empty")
                assertFalse(caches.isInOutage())

                l2.refusing = true
                overflow(users)
                assertEquals(2, env.overflowWarnings(), "the set overflowed again after it was empty")
            }
        }

    // 12. A slow round: the ttl of a key passes while the round is still busy with the key before it.

    /** The bytes another instance would leave in L2 for [key] after storing a new value of it. */
    private suspend fun TestScope.valueOfOtherInstance(
        mode: RefusedMode,
        key: Long,
    ): ByteArray {
        val elsewhere = RefusedEnv()
        return open(elsewhere, mode).use { caches ->
            caches.users(elsewhere, mode).put(key, UserDto("$key", "other"))
            checkNotNull(elsewhere.l2.peek("app:users:$key"))
        }
    }

    /**
     * Refuses at 0 s an `invalidate` of key 1 and then one of key 2, both with a ttl of 6 s. The retry `DEL` of key 1,
     * sent at 5 s, is held until 7 s and refused. At 6.5 s another instance stores a new value of key 2 in L2. [then]
     * runs at 7 s, with the bytes of that value.
     */
    private suspend fun TestScope.slowRound(
        env: RefusedEnv,
        mode: RefusedMode,
        then: suspend (users: SmartCache<Long, UserDto>, stored: ByteArray) -> Unit,
    ) {
        val stored = valueOfOtherInstance(mode, key = 2)
        val gate = Gate()
        var hold = false
        env.l2.hook = { op, key ->
            if (op == L2Op.DELETE && key == "app:users:1" && hold) {
                hold = false
                gate.pass()
                throw InMemoryL2Store.rejected()
            }
            env.refuse(op)
        }
        open(env, mode).use { caches ->
            val users = caches.users(env, mode, life = 6.seconds)
            users.get(1)
            users.get(2)
            env.refusals = 2
            assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }
            assertThrowsSuspend<SmartCacheException> { users.invalidate(2) }
            hold = true
            try {
                step(5.seconds)
                assertTrue(gate.reached.isCompleted, "the retry DEL of key 1 is under way")
                assertEquals(1, env.dels(2), "key 2 waits for key 1 in the same round")

                step(1500.milliseconds)
                env.l2.seed("app:users:2", stored)
                step(500.milliseconds)
                gate.release.complete(Unit)
                runCurrent()

                then(users, stored)
            } finally {
                gate.release.complete(Unit)
            }
        }
    }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a slow round does not send the DEL of a key whose ttl passed meanwhile`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            slowRound(env, mode) { _, stored ->
                // Until just before the next round, at 12 s.
                step(5.seconds - 1.milliseconds)

                assertAll(
                    { assertEquals(1, env.dels(2), "no retry DEL of key 2 after its ttl passed: ${env.l2.events}") },
                    {
                        assertArrayEquals(
                            stored,
                            env.l2.peek("app:users:2"),
                            "the value of the other instance is still in L2",
                        )
                    },
                )
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `after a slow round and the ttl of its keys none is left undeleted`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            slowRound(env, mode) { users, _ ->
                step(5.seconds)
                val dels = env.l2.events.count { it.startsWith("DEL") }

                assertReadsL2(env, users, key = 2, why = "key 2 is not left apart")
                repeat(4) { step(5.seconds) }

                assertEquals(dels, env.l2.events.count { it.startsWith("DEL") }, "no further DEL: ${env.l2.events}")
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a round that answers at once retries both keys before their ttl passes`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            open(env, mode).use { caches ->
                val users = caches.users(env, mode, life = 6.seconds)
                users.get(1)
                users.get(2)
                // The two of the callers and the retry of key 1.
                env.refusals = 3
                assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }
                assertThrowsSuspend<SmartCacheException> { users.invalidate(2) }

                step(5.seconds - 1.milliseconds)
                assertEquals(listOf(1, 1), listOf(env.dels(1), env.dels(2)), "not before 5 s")
                step(1.milliseconds)

                assertEquals(listOf(2, 2), listOf(env.dels(1), env.dels(2)), "both keys retried at 5 s")
            }
        }
}
