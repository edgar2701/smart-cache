// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.RecoveryScene.Companion.idOf
import io.github.edgar2701.smartcache.RecoveryScene.Companion.l2Key
import io.github.edgar2701.smartcache.internal.InvalidationBus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** §3.2 "Recovery": how many keys at a time, and a Valkey that stops answering with several of them in flight. */
class OutageRecoveryBatchTest {
    /**
     * A scene where each `DEL` takes 10 ms and each notice 5 ms. A key is in flight from its `DEL` to the end of that
     * `DEL` in `remote`, and to the end of its notice in `tiered`.
     */
    private class Counted(
        test: TestScope,
        mode: RefusedMode,
    ) {
        private val inFlight = HashSet<Long>()
        var peak = 0
        var sentWhileDown = 0
        private val tiered = mode == RefusedMode.TIERED
        val scene: RecoveryScene =
            RecoveryScene(
                test,
                mode,
                wrapBus = { real ->
                    object : InvalidationBus by real {
                        override suspend fun publish(message: String) {
                            scene.spend(5.milliseconds)
                            real.publish(message)
                            inFlight -= message.substringAfterLast('\n').toLong()
                        }
                    }
                },
            )

        init {
            scene.env.l2.hook = { op, key ->
                if (op == L2Op.DELETE) {
                    if (scene.caches.isInOutage()) sentWhileDown++
                    inFlight += idOf(key)
                    peak = maxOf(peak, inFlight.size)
                    scene.spend(10.milliseconds)
                    scene.env.refuse(op)
                }
            }
            scene.env.l2.afterOp = { op, key -> if (op == L2Op.DELETE && !tiered) inFlight -= idOf(key) }
        }

        fun reset() {
            inFlight.clear()
            peak = 0
            sentWhileDown = 0
        }
    }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `the pass deletes several keys at a time, never more than 50`(mode: RefusedMode) =
        runTest {
            val counted = Counted(this, mode)
            val scene = counted.scene
            val keys = (100L until 220L).toList()
            scene.caches.use {
                scene.outage(pending = keys)
                step(1.seconds)
                counted.reset()

                scene.recover()
                step(1.minutes)

                assertFalse(scene.caches.isInOutage())
                assertTrue(counted.peak in 2..50, "keys in flight at the same time: ${counted.peak}")
                keys.forEach { assertNull(scene.inL2(it), "key $it") }
                if (mode == RefusedMode.TIERED) assertEquals(keys, scene.announced().sorted())
                assertEquals(0, scene.caches.pendingCount())
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `the leftover keys are deleted several at a time, never more than 50`(mode: RefusedMode) =
        runTest {
            val counted = Counted(this, mode)
            val scene = counted.scene
            val leftovers = (100L until 220L).toList()
            scene.duringRecovery = {
                leftovers.forEach { scene.users.invalidate(it) }
                counted.reset()
            }
            scene.caches.use {
                scene.outage(pending = listOf(1))
                leftovers.forEach { scene.env.l2.seed(l2Key(it), "old".toByteArray()) }

                scene.recover()
                step(1.minutes)

                assertFalse(scene.caches.isInOutage())
                assertEquals(0, counted.sentWhileDown, "the leftover keys are deleted in normal mode")
                assertTrue(counted.peak in 2..50, "keys in flight at the same time: ${counted.peak}")
                leftovers.forEach { assertNull(scene.inL2(it), "key $it") }
                if (mode == RefusedMode.TIERED) assertEquals(listOf(1L) + leftovers, scene.announced().sorted())
                assertEquals(0, scene.caches.pendingCount())
            }
        }

    /** Guard: refused keys, of the pass and leftover, are retried one at a time. */
    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `the retries of refused keys send one key at a time`(mode: RefusedMode) =
        runTest {
            val counted = Counted(this, mode)
            val scene = counted.scene
            val keys = (1L..5L).toList()
            val leftovers = (6L..10L).toList()
            scene.duringRecovery = { leftovers.forEach { scene.users.invalidate(it) } }
            scene.caches.use {
                scene.outage(pending = keys, others = leftovers)
                scene.env.refusals = Int.MAX_VALUE
                scene.recover()
                step(1.seconds)
                assertFalse(scene.caches.isInOutage())
                var retried = 0
                var peak = 0
                val inFlight = HashSet<Long>()
                scene.env.l2.hook = { op, key ->
                    if (op == L2Op.DELETE) {
                        retried++
                        inFlight += idOf(key)
                        peak = maxOf(peak, inFlight.size)
                        scene.spend(10.milliseconds)
                        inFlight -= idOf(key)
                        scene.env.refuse(op)
                    }
                }

                step(12.seconds)

                assertTrue(retried >= 20, "two rounds at least: $retried")
                assertEquals(1, peak)
            }
        }

    @ParameterizedTest
    @EnumSource(RefusedMode::class)
    internal fun `a leftover key whose DEL was not sent yet is set apart, and a new change takes it out`(mode: RefusedMode) =
        runTest {
            val scene = RecoveryScene(this, mode)
            val env = scene.env
            val gate = Gate()
            var hold = false
            env.l2.hook = { op, _ -> if (op == L2Op.DELETE && hold) gate.pass() }
            val leftovers = (100L until 160L).toList()
            scene.duringRecovery = {
                leftovers.forEach { scene.users.invalidate(it) }
                hold = true
            }
            scene.caches.use {
                try {
                    scene.outage(pending = listOf(1), others = leftovers)
                    scene.recover()
                    assertFalse(scene.caches.isInOutage())
                    val unsent = leftovers.filter { env.dels(it) == 0 }
                    assertTrue(unsent.size in 10..58, "several in flight, at most 50: ${60 - unsent.size} sent")
                    val key = unsent.last()

                    var from = env.l2.events.size
                    assertEquals(UserDto("$key", "new"), scene.users.get(key))
                    assertEquals(emptyList<String>(), scene.events(from), "neither read nor written")

                    hold = false
                    scene.users.invalidate(key)
                    from = env.l2.events.size
                    scene.users.get(key)
                    assertTrue("GET ${l2Key(key)}" in scene.events(from), "out of the set: ${scene.events(from)}")

                    gate.release.complete(Unit)
                    runCurrent()
                    leftovers.filter { it != key }.forEach { assertNull(scene.inL2(it), "key $it") }
                    assertEquals(0, scene.caches.pendingCount())
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    /**
     * Five pending keys. 1 is done; 2 has its `DEL` done and its notice unanswered (`tiered`), or its `DEL` unanswered
     * (`remote`); 3 and 5 have their `DEL` unanswered; 4 is the one whose failure is known first, in [failing].
     */
    @ParameterizedTest(name = "{0}: the first failure is a {1}")
    @CsvSource("TIERED, DEL", "TIERED, notice", "REMOTE, DEL", "REMOTE_WITH_OUTAGE_TTL, DEL")
    internal fun `a Valkey that stops answering in the pass leaves pending every key not done`(
        mode: RefusedMode,
        failing: String,
    ) = runTest {
        val silence = Gate()
        var stopping = false

        suspend fun unanswered(): Nothing {
            silence.pass()
            throw InMemoryL2Store.unavailable()
        }
        lateinit var scene: RecoveryScene
        scene =
            RecoveryScene(
                this,
                mode,
                wrapBus = { real ->
                    object : InvalidationBus by real {
                        override suspend fun publish(message: String) {
                            val key = message.substringAfterLast('\n').toLong()
                            if (stopping && key == 2L) unanswered()
                            if (stopping && key == 4L && failing == "notice") {
                                scene.spend(10.milliseconds)
                                throw InMemoryL2Store.unavailable()
                            }
                            real.publish(message)
                        }
                    }
                },
            )
        val env = scene.env
        env.l2.hook = { op, key ->
            if (op == L2Op.DELETE && stopping) {
                val id = idOf(key)
                if (id == 3L || id == 5L || (id == 2L && mode != RefusedMode.TIERED)) unanswered()
                if (id == 4L && failing == "DEL") {
                    scene.spend(10.milliseconds)
                    throw InMemoryL2Store.unavailable()
                }
            }
        }
        val keys = (1L..5L).toList()
        scene.caches.use {
            try {
                scene.outage(pending = keys)
                stopping = true
                val before = keys.associateWith { env.dels(it) }

                scene.recover()
                step(100.milliseconds)

                keys.forEach { assertEquals(before.getValue(it) + 1, env.dels(it), "in flight together: ${env.l2.events}") }
                silence.release.complete(Unit)
                runCurrent()
                assertTrue(scene.caches.isInOutage())
                assertTrue(scene.caches.pendingCount() in 4..5, "2 to 5 are pending: ${scene.caches.pendingCount()}")

                stopping = false
                val from = env.l2.events.size
                val published = env.hub.published.size
                scene.recover()
                step(1.seconds)

                assertFalse(scene.caches.isInOutage())
                val again = scene.events(from)
                val announced = scene.announced().drop(published)
                (2L..5L).forEach {
                    assertTrue("DEL ${l2Key(it)}" in again, "key $it is deleted again: $again")
                    if (mode == RefusedMode.TIERED) assertTrue(it in announced, "key $it is announced: $announced")
                }
                assertEquals(0, scene.caches.pendingCount())
            } finally {
                silence.release.complete(Unit)
            }
        }
    }

    /**
     * A `CancellationException` that does not come from cancelling the probe is a failure of the pass, as any other one:
     * 60 pending keys, and one `DEL` or one notice of the first recovery throws it while the others are in flight.
     */
    @ParameterizedTest(name = "{0}: thrown by the {1}")
    @CsvSource("TIERED, DEL", "TIERED, notice", "REMOTE, DEL", "REMOTE_WITH_OUTAGE_TTL, DEL")
    internal fun `a foreign CancellationException in the pass keeps the outage mode and every key not done`(
        mode: RefusedMode,
        failing: String,
    ) = runTest {
        var armed = false

        fun thrown(
            order: String,
            key: Long,
        ) {
            if (armed && order == failing && key == 4L) {
                armed = false
                throw CancellationException("foreign")
            }
        }
        lateinit var scene: RecoveryScene
        scene =
            RecoveryScene(
                this,
                mode,
                wrapBus = { real ->
                    object : InvalidationBus by real {
                        override suspend fun publish(message: String) {
                            scene.spend(5.milliseconds)
                            thrown("notice", message.substringAfterLast('\n').toLong())
                            real.publish(message)
                        }
                    }
                },
            )
        val env = scene.env
        env.l2.hook = { op, key ->
            if (op == L2Op.DELETE) {
                scene.spend(10.milliseconds)
                thrown("DEL", idOf(key))
            }
        }
        val keys = (1L..60L).toList()
        scene.caches.use {
            scene.outage(pending = keys)
            armed = true

            scene.recover()
            step(1.seconds)

            assertFalse(armed, "the exception was thrown: ${env.l2.events}")
            assertTrue(scene.caches.isInOutage(), "a failed pass keeps the outage mode: ${env.logger.messages}")
            val done =
                keys.count { scene.inL2(it) == null && (mode != RefusedMode.TIERED || it in scene.announced()) }
            assertTrue(
                scene.caches.pendingCount() in maxOf(1, keys.size - done)..keys.size,
                "$done keys done, ${scene.caches.pendingCount()} pending",
            )
            assertEquals(UserDto("4", "new"), scene.users.get(4))

            val from = env.l2.events.size
            val published = env.hub.published.size
            scene.recover()
            step(1.seconds)

            assertFalse(scene.caches.isInOutage())
            assertEquals(0, scene.caches.pendingCount())
            val again = scene.events(from)
            val announced = scene.announced()
            assertTrue("DEL ${l2Key(4)}" in again, "key 4 is deleted again: $again")
            if (mode == RefusedMode.TIERED) {
                assertTrue(4L in announced.drop(published), "key 4 is announced by the next recovery: $announced")
            }
            keys.forEach {
                assertNull(scene.inL2(it), "key $it")
                if (mode == RefusedMode.TIERED) assertTrue(it in announced, "key $it is announced: $announced")
                assertEquals(UserDto("$it", "new"), scene.users.get(it))
            }
        }
    }
}
