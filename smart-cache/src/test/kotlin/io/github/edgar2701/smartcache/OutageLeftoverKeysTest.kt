// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.RecoveryScene.Companion.idOf
import io.github.edgar2701.smartcache.RecoveryScene.Companion.l2Key
import io.github.edgar2701.smartcache.internal.InvalidationBus
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.OutageLimits
import io.github.edgar2701.smartcache.internal.RecoveryStep
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** §3.2 "Leftover keys": the keys changed during the recovery, after its pass took the pending ones. */
class OutageLeftoverKeysTest {
    @ParameterizedTest(name = "{0}, changed at {1}")
    @CsvSource(
        "TIERED, BUMP_MARKS",
        "TIERED, CLEAR_MEMORY",
        "TIERED, SWITCH",
        "REMOTE, BUMP_MARKS",
        "REMOTE, SWITCH",
        "REMOTE_WITH_OUTAGE_TTL, BUMP_MARKS",
        "REMOTE_WITH_OUTAGE_TTL, SWITCH",
    )
    internal fun `one pass only, and the leftover key is deleted and announced at once after the return`(
        mode: RefusedMode,
        at: RecoveryStep,
    ) = runTest {
        val scene = RecoveryScene(this, mode, at)
        val env = scene.env
        var switchedAt = -1L
        var deletedAt = -1L
        var deletedWhileDown = false
        env.l2.hook = { op, key ->
            if (op == L2Op.DELETE && idOf(key) == 7L) {
                deletedAt = testScheduler.currentTime
                deletedWhileDown = scene.caches.isInOutage()
            }
        }
        scene.duringRecovery = {
            switchedAt = testScheduler.currentTime
            scene.users.invalidate(7)
        }
        scene.caches.use {
            scene.outage(pending = listOf(1), others = listOf(7))

            scene.recover()

            assertFalse(scene.caches.isInOutage())
            for (step in RecoveryStep.values()) {
                assertEquals(1, env.l2.events.count { it == "STEP $step" }, "one pass only: ${env.l2.events}")
            }
            assertEquals(1, env.dels(7), env.l2.events.toString())
            assertFalse(deletedWhileDown, "the leftover key is deleted after the return to normal mode")
            assertEquals(switchedAt, deletedAt, "at once, without waiting for a round of retries")
            assertNull(scene.inL2(7))
            if (mode == RefusedMode.TIERED) assertTrue(7L in scene.announced(), env.hub.published.toString())

            step(1.minutes)
            assertEquals(1, env.dels(7), "deleted once: ${env.l2.events}")
            assertEquals(0, scene.caches.pendingCount())
            assertEquals(
                listOf("WARNING", "INFO"),
                env.logger.messages.map { it.substringBefore(' ') },
                "only the lines of entering and leaving the outage: ${env.logger.messages}",
            )
        }
    }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `until its DEL is done a get of a leftover key does not touch L2 nor return the old value`(mode: RefusedMode) =
        runTest {
            val scene = RecoveryScene(this, mode)
            val env = scene.env
            val gate = Gate()
            env.l2.hook = { op, key -> if (op == L2Op.DELETE && idOf(key) == 7L) gate.pass() }
            scene.duringRecovery = { scene.users.invalidate(7) }
            scene.caches.use {
                try {
                    scene.outage(pending = listOf(1), others = listOf(7, 2))
                    scene.recover()
                    assertFalse(scene.caches.isInOutage(), "the leftover key does not hold the return to normal mode")
                    assertTrue(gate.reached.isCompleted, "its DEL was sent")
                    val from = env.l2.events.size

                    repeat(3) { assertEquals(UserDto("7", "new"), scene.users.get(7)) }
                    step(11.seconds)
                    assertEquals(UserDto("7", "new"), scene.users.get(7), "also after outageTtl")

                    assertEquals(emptyList<String>(), scene.events(from).filter { it.endsWith(" ${l2Key(7)}") })
                    assertTrue(scene.inL2(7)!!.contains("old"), "L2 still holds the old value")

                    gate.release.complete(Unit)
                    runCurrent()
                    assertNull(scene.inL2(7))
                    val after = env.l2.events.size

                    assertEquals(UserDto("7", "new"), scene.users.get(7))

                    assertEquals(
                        listOf("GET ${l2Key(7)}", "SET-NX ${l2Key(7)}"),
                        scene.events(after),
                        "dropped from memory and using L2 again",
                    )
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a leftover key whose DEL is refused becomes undeleted and is retried every 5 s`(mode: RefusedMode) =
        runTest {
            val scene = RecoveryScene(this, mode)
            val env = scene.env
            var deletedWhileDown = false
            env.l2.hook = { op, key ->
                if (op == L2Op.DELETE && idOf(key) == 7L && scene.caches.isInOutage()) deletedWhileDown = true
                env.refuse(op)
            }
            scene.duringRecovery = {
                scene.users.invalidate(7)
                env.refusals = Int.MAX_VALUE
            }
            scene.caches.use {
                scene.outage(pending = listOf(1), others = listOf(7))
                scene.recover()

                assertFalse(scene.caches.isInOutage())
                assertEquals(1, env.dels(7), env.l2.events.toString())
                assertFalse(deletedWhileDown, "its DEL was sent in normal mode")
                assertEquals(
                    listOf("WARNING", "INFO", "WARNING"),
                    env.logger.messages.map { it.substringBefore(' ') },
                    env.logger.messages.toString(),
                )
                assertTrue("RequestException" in env.logger.messages.last(), env.logger.messages.last())
                val from = env.l2.events.size
                assertEquals(UserDto("7", "new"), scene.users.get(7))
                assertFalse("GET ${l2Key(7)}" in scene.events(from), "set apart")

                step(4_999.milliseconds)
                assertEquals(1, env.dels(7), "no retry before 5 s")
                step(1.milliseconds)
                assertEquals(2, env.dels(7), env.l2.events.toString())
                step(5.seconds)
                assertEquals(3, env.dels(7), env.l2.events.toString())

                env.refusals = 0
                step(5.seconds)
                assertEquals(4, env.dels(7), env.l2.events.toString())
                assertNull(scene.inL2(7))
                if (mode == RefusedMode.TIERED) assertTrue(7L in scene.announced(), env.hub.published.toString())
                assertEquals(
                    "INFO",
                    env.logger.messages
                        .last()
                        .substringBefore(' '),
                    env.logger.messages.toString(),
                )
                assertEquals(4, env.logger.messages.size, env.logger.messages.toString())
                val after = env.l2.events.size
                scene.users.get(7)
                assertTrue("GET ${l2Key(7)}" in scene.events(after), "uses L2 again")
                step(1.minutes)
                assertEquals(4, env.dels(7), "no more retries")
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a refused leftover key has its warning while another leftover key is not deleted yet`(mode: RefusedMode) =
        runTest {
            val scene = RecoveryScene(this, mode)
            val env = scene.env
            val gate = Gate()
            var refuse = false
            var hold = false
            env.l2.hook = { op, key ->
                if (op == L2Op.DELETE && refuse && idOf(key) == 7L) throw InMemoryL2Store.rejected()
                if (op == L2Op.DELETE && hold && idOf(key) == 8L) gate.pass()
            }
            scene.duringRecovery = {
                scene.users.invalidate(8)
                scene.users.invalidate(7)
                refuse = true
                hold = true
            }
            scene.caches.use {
                try {
                    scene.outage(pending = listOf(1), others = listOf(7, 8))
                    scene.recover()

                    assertFalse(scene.caches.isInOutage())
                    assertEquals(1, env.warnings().count { "RequestException" in it }, env.logger.messages.toString())
                    val from = env.l2.events.size
                    scene.users.get(7)
                    scene.users.get(8)
                    assertFalse(scene.events(from).any { it.startsWith("GET") }, "both are set apart")

                    hold = false
                    gate.release.complete(Unit)
                    runCurrent()
                    assertNull(scene.inL2(8))
                    assertEquals(3, env.logger.messages.size, "one key is left: ${env.logger.messages}")

                    refuse = false
                    step(5.seconds)
                    assertNull(scene.inL2(7))
                    assertEquals(4, env.logger.messages.size, env.logger.messages.toString())
                    assertEquals(
                        "INFO",
                        env.logger.messages
                            .last()
                            .substringBefore(' '),
                    )
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource(
        "TIERED, invalidate",
        "TIERED, put",
        "REMOTE, invalidate",
        "REMOTE, put",
        "REMOTE_WITH_OUTAGE_TTL, invalidate",
        "REMOTE_WITH_OUTAGE_TTL, put",
    )
    internal fun `a leftover key changed again in normal mode before its DEL ends consistent`(
        mode: RefusedMode,
        change: String,
    ) = runTest {
        // With the limiter: the order of the new change waits for the uncompleted DEL of the key.
        val scene = RecoveryScene(this, mode, wrapStore = { LimitedL2Store(it) })
        val env = scene.env
        val gate = Gate()
        var hold = false
        env.l2.hook = { op, key ->
            if (op == L2Op.DELETE && hold && idOf(key) == 7L) {
                hold = false
                gate.pass()
            }
        }
        scene.duringRecovery = {
            scene.users.invalidate(7)
            hold = true
        }
        scene.caches.use {
            try {
                scene.outage(pending = listOf(1), others = listOf(7))
                scene.recover()
                assertFalse(scene.caches.isInOutage())
                assertTrue(gate.reached.isCompleted, "the DEL of the leftover key was sent")

                env.version = "newest"
                val again =
                    async {
                        runCatching {
                            if (change == "put") scene.users.put(7, UserDto("7", "newest")) else scene.users.invalidate(7)
                        }
                    }
                runCurrent()
                gate.release.complete(Unit)
                runCurrent()
                assertTrue(again.isCompleted)
                again.await().getOrThrow()

                if (change == "put") {
                    assertTrue(scene.inL2(7)!!.contains("newest"), env.l2.events.toString())
                } else {
                    assertNull(scene.inL2(7))
                }
                val from = env.l2.events.size
                assertEquals(UserDto("7", "newest"), scene.users.get(7))
                assertTrue("GET ${l2Key(7)}" in scene.events(from), "out of the set: ${scene.events(from)}")
                if (mode == RefusedMode.TIERED) assertTrue(7L in scene.announced(), env.hub.published.toString())

                step(1.minutes)
                assertEquals(0, scene.caches.pendingCount())
                assertEquals(if (change == "put") 1 else 2, env.dels(7), "no retry: ${env.l2.events}")
                assertEquals(2, env.logger.messages.size, env.logger.messages.toString())
            } finally {
                gate.release.complete(Unit)
            }
        }
    }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a leftover DEL without answer enters outage mode again and no leftover key is lost`(mode: RefusedMode) =
        runTest {
            val scene = RecoveryScene(this, mode)
            val env = scene.env
            val gate = Gate()
            var silent = false
            var hold = false
            env.l2.hook = { op, key ->
                if (op == L2Op.DELETE && hold && idOf(key) == 9L) {
                    hold = false
                    gate.pass()
                    throw InMemoryL2Store.unavailable()
                }
                if (op == L2Op.DELETE && silent && idOf(key) == 8L) throw InMemoryL2Store.unavailable()
            }
            scene.duringRecovery = {
                listOf(7L, 9L, 8L).forEach { scene.users.invalidate(it) }
                silent = true
                hold = true
            }
            scene.caches.use {
                try {
                    scene.outage(pending = listOf(1), others = listOf(7, 8, 9))
                    scene.recover()

                    assertEquals(
                        listOf("WARNING", "INFO", "WARNING"),
                        env.logger.messages.map { it.substringBefore(' ') },
                        "it returned to normal mode and entered again: ${env.logger.messages}",
                    )
                    assertTrue(scene.caches.isInOutage())
                    assertTrue(scene.caches.pendingCount() in 2..3, "8 and 9 are pending: ${scene.caches.pendingCount()}")

                    gate.release.complete(Unit)
                    runCurrent()
                    silent = false
                    step(5.seconds)

                    assertFalse(scene.caches.isInOutage())
                    for (key in listOf(7L, 8L, 9L)) {
                        assertNull(scene.inL2(key), "key $key: ${env.l2.events}")
                        if (mode == RefusedMode.TIERED) assertTrue(key in scene.announced(), "key $key: ${env.hub.published}")
                    }
                    assertEquals(0, scene.caches.pendingCount())
                    assertEquals(4, env.logger.messages.size, env.logger.messages.toString())
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    @Test
    fun `a leftover notice without answer enters outage mode again and is published by the next recovery`() =
        runTest {
            var silent = false
            val scene =
                RecoveryScene(
                    this,
                    RefusedMode.TIERED,
                    wrapBus = { real ->
                        object : InvalidationBus by real {
                            override suspend fun publish(message: String) {
                                if (silent && message.endsWith("\n7")) throw InMemoryL2Store.unavailable()
                                real.publish(message)
                            }
                        }
                    },
                )
            val env = scene.env
            scene.duringRecovery = {
                scene.users.invalidate(7)
                silent = true
            }
            scene.caches.use {
                scene.outage(pending = listOf(1), others = listOf(7))
                scene.recover()

                assertEquals(
                    listOf("WARNING", "INFO", "WARNING"),
                    env.logger.messages.map { it.substringBefore(' ') },
                    env.logger.messages.toString(),
                )
                assertEquals(1, scene.caches.pendingCount())

                silent = false
                step(5.seconds)
                assertFalse(scene.caches.isInOutage())
                assertTrue(7L in scene.announced(), env.hub.published.toString())
                assertEquals(0, scene.caches.pendingCount())
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `close before the leftover keys are deleted counts them in its warning`(mode: RefusedMode) =
        runTest {
            val scene = RecoveryScene(this, mode)
            val env = scene.env
            val gate = Gate()
            var hold = false
            env.l2.hook = { op, _ -> if (op == L2Op.DELETE && hold) gate.pass() }
            val leftovers = (987_000L until 987_060L).toList()
            scene.duringRecovery = {
                leftovers.forEach { scene.users.invalidate(it) }
                hold = true
            }
            scene.caches.use {
                try {
                    scene.outage(pending = listOf(1), others = leftovers)
                    scene.recover()
                    assertFalse(scene.caches.isInOutage())
                    val from = env.logger.messages.size

                    scene.caches.close()

                    val closing = env.warnings(from)
                    assertEquals(1, closing.size, env.logger.messages.toString())
                    assertTrue(Regex("\\b60\\b").containsMatchIn(closing.single()), closing.single())
                    assertFalse("987" in env.logger.text(), "no keys in the log")
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    /** A foreign `CancellationException`, twice for each of some keys: in the first deletion and in the next round. */
    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a foreign CancellationException in a leftover DEL loses no key`(mode: RefusedMode) =
        runTest {
            val scene = RecoveryScene(this, mode)
            val env = scene.env
            val leftovers = (100L until 160L).toList()
            val failing = setOf(100L, 101L, 130L)
            val thrown = HashMap<Long, Int>()
            var armed = false
            env.l2.hook = { op, key ->
                if (op == L2Op.DELETE && armed) {
                    scene.spend(10.milliseconds)
                    val id = idOf(key)
                    if (id in failing && thrown.getOrDefault(id, 0) < 2) {
                        thrown.merge(id, 1, Int::plus)
                        throw CancellationException("foreign")
                    }
                }
            }
            scene.duringRecovery = {
                leftovers.forEach { scene.users.invalidate(it) }
                armed = true
            }
            scene.caches.use {
                scene.outage(pending = listOf(1), others = leftovers)
                scene.recover()
                step(1.seconds)

                assertFalse(scene.caches.isInOutage())
                (leftovers - failing).forEach { assertNull(scene.inL2(it), "key $it") }
                val from = env.l2.events.size
                failing.forEach { assertEquals(UserDto("$it", "new"), scene.users.get(it)) }
                assertEquals(emptyList<String>(), scene.events(from), "still set apart")

                step(11.seconds)

                assertEquals(failing.associateWith { 2 }, thrown)
                leftovers.forEach {
                    assertNull(scene.inL2(it), "key $it")
                    if (mode == RefusedMode.TIERED) assertTrue(it in scene.announced(), "key $it")
                }
                assertEquals(0, scene.caches.pendingCount())
            }
        }

    /** Guard: the leftover keys, not deleted yet, take their place in the limit also after the return to normal mode. */
    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `leftover keys count in the shared limit after the return to normal mode`(mode: RefusedMode) =
        runTest {
            // The keys from 1 000 on are refused and announced to nobody, without a record: there are 100 000 of them.
            val scene =
                RecoveryScene(
                    this,
                    mode,
                    wrapStore = { real ->
                        object : L2Store by real {
                            override suspend fun delete(key: String) {
                                if (idOf(key) >= 1_000L) throw InMemoryL2Store.rejected()
                                real.delete(key)
                            }
                        }
                    },
                    wrapBus = { real ->
                        object : InvalidationBus by real {
                            override suspend fun publish(message: String) {
                                if (message.substringAfterLast('\n').toLong() < 1_000L) real.publish(message)
                            }
                        }
                    },
                )
            val env = scene.env
            val gate = Gate()
            var hold = false
            env.l2.hook = { op, _ -> if (op == L2Op.DELETE && hold) gate.pass() }
            val leftovers = (100L until 110L).toList()
            scene.duringRecovery = {
                leftovers.forEach { scene.users.invalidate(it) }
                hold = true
            }

            suspend fun refused(key: Long) {
                runCatching { scene.users.invalidate(key) }
            }

            fun overflows() = env.warnings().count { "changed keys are waiting to be deleted from Valkey" in it }
            scene.caches.use {
                try {
                    scene.outage(pending = listOf(1), others = leftovers)
                    scene.recover()
                    assertFalse(scene.caches.isInOutage())

                    val room = OutageLimits.PENDING_LIMIT - leftovers.size
                    for (key in 1_000L until 1_000L + room) refused(key)
                    assertEquals(0, overflows(), "the limit is just reached")

                    refused(1_000L + room)
                    assertEquals(1, overflows(), "one key over the limit, counting the 10 leftover ones")
                    assertFalse(scene.caches.isInOutage())
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    /**
     * Guard: the `DEL` of the leftover key fails for a cause that is neither a refusal nor no answer, so it stays
     * leftover until the `ttl` of its cache (10 minutes) passes.
     */
    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a leftover key whose ttl passes before its DEL succeeds is not tracked any more, without a line`(mode: RefusedMode) =
        runTest {
            val scene = RecoveryScene(this, mode)
            val env = scene.env
            var broken = false
            env.l2.hook = { op, key ->
                if (op == L2Op.DELETE && broken && idOf(key) == 7L) throw IllegalStateException("broken")
            }
            scene.duringRecovery = {
                scene.users.invalidate(7)
                broken = true
            }
            scene.caches.use {
                scene.outage(pending = listOf(1), others = listOf(7))
                scene.recover()
                assertFalse(scene.caches.isInOutage())

                step(9.minutes)
                assertTrue(env.dels(7) > 2, "retried in rounds: ${env.dels(7)}")
                var from = env.l2.events.size
                scene.users.get(7)
                assertFalse("GET ${l2Key(7)}" in scene.events(from), "still set apart before its ttl")
                val lines = env.logger.messages.toList()
                assertEquals(
                    listOf("WARNING", "INFO", "WARNING"),
                    lines.map { it.substringBefore(' ') },
                    "entering, leaving and one line for the failure of the retry: $lines",
                )

                step(1.minutes + 10.seconds)
                val sent = env.dels(7)
                from = env.l2.events.size
                scene.users.get(7)
                assertTrue("GET ${l2Key(7)}" in scene.events(from), "uses L2 again: ${scene.events(from)}")
                step(1.minutes)
                assertEquals(sent, env.dels(7), "no more retries")

                scene.caches.close()
                assertEquals(lines, env.logger.messages.toList(), "no line when it expires, nor when closing")
            }
        }
}
