// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.OutageMode
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** `close()`: one last event per cache with what is left as `untracked`, within the wait of the listener. */
@Timeout(120)
internal class RefusedEventsCloseTest {
    /** Virtual time for the cache, the real events thread for the listener: `close()` blocks the thread of the test. */
    private fun TestScope.scene(
        mode: RefusedMode,
        listener: RecordingListener = RecordingListener(),
        listenerWait: Duration = 30.seconds,
        closeWait: Duration = 5.seconds,
    ) = EventsScene(this, mode, listener = listener, realEvents = true, listenerWait = listenerWait, closeWait = closeWait)

    /** The number of the `WARNING` of `close()`. */
    private fun EventsScene.lostAtClose(): Long {
        val line = env.warnings().single { "Closing with" in it }
        return checkNotNull(Regex("Closing with (\\d+) changed keys").find(line)).groupValues[1].toLong()
    }

    private suspend fun TestScope.firstRefusal(scene: EventsScene) {
        scene.env.refusals = Int.MAX_VALUE
        scene.env.setRefusals = Int.MAX_VALUE
        scene.invalidate(1)
        runCurrent()
        scene.listener.awaitChanges()
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `close counts every key of its warning as untracked, within the second, and waiting is 0`(mode: RefusedMode) =
        runTest {
            scene(mode).use { scene ->
                firstRefusal(scene)
                scene.invalidate(2)
                scene.goDown()
                scene.invalidate(3)
                scene.put(4)

                scene.caches.close()

                val events = scene.events
                assertEquals(2, events.size, "the first one and the last one: $events")
                assertEquals(4L, scene.lostAtClose())
                assertEquals(Changes(refused = 2, untracked = 4, waiting = 0, reason = REFUSAL), total(events))
                assertBalanced(events, neverRefused = mapOf("users" to 2L))
                step(120.seconds)
                assertEquals(events, scene.events, "after close() nothing is counted")
                assertFalse(scene.env.warnings().any { "In the last minute" in it }, scene.env.logger.text())
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `each cache gets its last event, and their untracked add up to the warning of close`(mode: RefusedMode) =
        runTest {
            scene(mode).use { scene ->
                val orders = scene.cache("orders")
                firstRefusal(scene)
                scene.invalidate(2)
                scene.invalidate(1, orders)
                runCurrent()
                scene.listener.awaitChanges()

                scene.caches.close()

                val byCache = scene.events.groupBy { it.cacheName }
                assertEquals(2L, byCache.getValue("users").sumOf { it.untracked })
                assertEquals(1L, byCache.getValue("orders").sumOf { it.untracked })
                assertEquals(3L, scene.lostAtClose())
                assertEquals(listOf(0, 0), byCache.values.map { it.last().waiting })
                assertBalanced(scene.events)
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `an order still under way at close counts untracked, and its later refusal counts nothing`(mode: RefusedMode) =
        runTest {
            scene(mode, closeWait = 100.milliseconds).use { scene ->
                val gate = Gate()
                scene.env.l2.hook = { op, _ ->
                    if (op == L2Op.DELETE) {
                        gate.pass()
                        throw InMemoryL2Store.rejected()
                    }
                }
                val changing = async { scene.invalidate(1) }
                runCurrent()

                scene.caches.close()
                gate.release.complete(Unit)
                changing.await()
                step(120.seconds)

                assertEquals(listOf(Changes(untracked = 1)), scene.events)
                assertEquals(1L, scene.lostAtClose())
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `close delivers what was waiting for the second although no key is left`(mode: RefusedMode) =
        runTest {
            scene(mode).use { scene ->
                firstRefusal(scene)
                scene.env.refusals = 0
                scene.users.invalidate(1)

                scene.caches.close()

                assertEquals(
                    listOf(Changes(refused = 1, waiting = 1, reason = REFUSAL), Changes(deleted = 1)),
                    scene.events,
                )
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `close with nothing to tell sends no event`(mode: RefusedMode) =
        runTest {
            scene(mode).use { scene ->
                scene.users.invalidate(1)

                scene.caches.close()

                assertEquals(emptyList<Changes>(), scene.events)
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `close discards the last events of a busy listener and no call starts after it returns`(mode: RefusedMode) =
        runTest {
            val block = Block()
            val listener = RecordingListener(refusedChanges = { block.hold() })
            scene(mode, listener, listenerWait = 500.milliseconds).use { scene ->
                try {
                    scene.env.refusals = Int.MAX_VALUE
                    scene.invalidate(1)
                    runCurrent()
                    block.awaitEntered()
                    scene.invalidate(2)

                    val took = measureTime { scene.caches.close() }

                    assertTrue(took >= 400.milliseconds, "close() did not wait for the busy listener: $took")
                    assertTrue(took < 20.seconds, "$took")
                } finally {
                    block.release()
                }
                assertEventsThreadEnds(scene.runtime.requireEventsThread())
                step(5.seconds)
                assertEquals(1, scene.events.size, "${scene.events}")
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `close from the listener discards the last events`(mode: RefusedMode) =
        runTest {
            val block = Block()
            val caches = AtomicReference<SmartCaches>()
            val listener =
                RecordingListener(
                    refusedChanges = {
                        block.hold()
                        caches.get().close()
                    },
                )
            scene(mode, listener).use { scene ->
                caches.set(scene.caches)
                try {
                    scene.env.refusals = Int.MAX_VALUE
                    scene.invalidate(1)
                    runCurrent()
                    block.awaitEntered()
                    scene.invalidate(2)
                } finally {
                    block.release()
                }

                assertEventsThreadEnds(scene.runtime.requireEventsThread())

                assertEquals(1, scene.events.size, "${scene.events}")
                assertThrowsSuspend<IllegalStateException> { scene.users.get(2) }
            }
        }

    /** Returns once [closer] is inside `OutageMode.close`, waiting for what is under way. */
    private fun awaitWaitingForOrders(closer: Thread) {
        val from = System.nanoTime()
        while (closer.stackTrace.none { it.className == OutageMode::class.java.name && it.methodName.startsWith("close") }) {
            check(closer.state != Thread.State.TERMINATED) { "close() did not wait for the orders under way" }
            check(System.nanoTime() - from < 30.seconds.inWholeNanoseconds) { "close() neither waits nor returns" }
            Thread.onSpinWait()
        }
    }

    /**
     * While closing, a notice without answer leaves as pending a key that is also undeleted. A `DEL` of it that succeeds
     * then does not count `deleted`: `close()` counts it as `untracked`.
     */
    @Test
    fun `a key pending and undeleted at once while closing is closed once, as untracked`() =
        runTest {
            lateinit var bus: NoticeBus
            val notice = Gate()
            val del = Gate()
            var deletes = 0
            // Inline: close() runs on its own thread and the test dispatcher could not run the delivery of its events.
            EventsScene(
                this,
                RefusedMode.TIERED,
                wrapBus = { inner -> NoticeBus(inner).also { bus = it } },
                eventDispatcher = Executor { it.run() }.asCoroutineDispatcher(),
                listenerWait = 30.seconds,
                closeWait = 30.seconds,
            ).use { scene ->
                scene.env.l2.hook = { op, _ ->
                    if (op == L2Op.DELETE) {
                        when (++deletes) {
                            1 -> throw InMemoryL2Store.rejected()
                            2 -> del.pass()
                        }
                    }
                }
                try {
                    bus.gate = notice
                    val refused = async { scene.invalidate(1) }
                    runCurrent()
                    val accepted = async { scene.invalidate(1) }
                    runCurrent()
                    assertTrue(notice.reached.isCompleted && del.reached.isCompleted)
                    val closer = thread(isDaemon = true) { scene.caches.close() }
                    awaitWaitingForOrders(closer)

                    bus.failure = InMemoryL2Store.unavailable()
                    notice.release.complete(Unit)
                    refused.await()
                    bus.failure = null
                    del.release.complete(Unit)
                    accepted.await()
                    closer.join(60_000)

                    assertFalse(closer.isAlive, "close() did not return")
                    assertEquals(
                        listOf(Changes(refused = 1, waiting = 1, reason = REFUSAL), Changes(untracked = 1)),
                        scene.events,
                    )
                    assertBalanced(scene.events)
                } finally {
                    notice.release.complete(Unit)
                    del.release.complete(Unit)
                }
            }
        }
}
