// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.RecoveryScene.Companion.idOf
import io.github.edgar2701.smartcache.RecoveryScene.Companion.l2Key
import io.github.edgar2701.smartcache.internal.InvalidationBus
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
}
