// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.ManagedCache
import io.github.edgar2701.smartcache.internal.OutageLimits
import io.github.edgar2701.smartcache.internal.OutageMode
import io.github.edgar2701.smartcache.internal.RecoveryStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The rows of the table of task 12.3 about the limit of the tracked keys, and the keys that cannot be tracked. */
@Timeout(300)
internal class RefusedEventsLimitTest {
    private val limit = OutageLimits.PENDING_LIMIT.toLong()

    private fun scene(
        test: TestScope,
        mode: RefusedMode,
        at: RecoveryStep = RecoveryStep.BUMP_MARKS,
    ) = EventsScene(test, mode, at = at, wrapStore = ::FillerStore, wrapBus = ::FillerBus)

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a refusal with the limit full counts refused and untracked`(mode: RefusedMode) =
        runTest {
            scene(this, mode).use { scene ->
                scene.fill(extra = 1)
                step(1.seconds)

                val events = scene.events

                assertEquals(
                    Changes(refused = limit + 1, untracked = 1, waiting = limit.toInt(), reason = REFUSAL),
                    total(events),
                )
                assertBalanced(events)
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `each change in an outage with the limit full counts untracked`(mode: RefusedMode) =
        runTest {
            scene(this, mode).use { scene ->
                scene.goDown()
                scene.fill()
                step(1.seconds)
                assertEquals(emptyList<Changes>(), scene.newEvents(), "all of them fit")

                scene.invalidate(1)
                assertEquals(listOf(Changes(untracked = 1)), scene.newEvents())
                scene.invalidate(1)
                scene.put(2)
                step(1.seconds)

                assertEquals(listOf(Changes(untracked = 2)), scene.newEvents(), "the same key counts each time")
                assertBalanced(scene.events, neverRefused = mapOf("users" to 3L))
            }
        }

    /**
     * The recovery takes the keys that are pending, and while its `DEL` of them is under way the limit fills up. Then
     * the `DEL` ends with [failure].
     */
    private suspend fun TestScope.recoveryWithTheLimitFilled(
        scene: EventsScene,
        failure: Exception,
    ) {
        val gate = Gate()
        var hold = true
        scene.env.l2.hook = { op, _ ->
            if (op == L2Op.DELETE && hold) {
                hold = false
                gate.pass()
                throw failure
            }
        }
        try {
            scene.comeBack()
            assertTrue(gate.reached.isCompleted, "the DEL of the recovery is under way")
            scene.fill()
            gate.release.complete(Unit)
            step(1.seconds)
        } finally {
            gate.release.complete(Unit)
        }
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a refused key that does not fit when a failed recovery puts it back counts untracked`(mode: RefusedMode) =
        runTest {
            scene(this, mode).use { scene ->
                scene.env.refusals = 1
                scene.invalidate(1)
                step(1.seconds)
                scene.goDown()
                assertEquals(listOf(Changes(refused = 1, waiting = 1, reason = REFUSAL)), scene.newEvents())

                recoveryWithTheLimitFilled(scene, InMemoryL2Store.unavailable())

                assertTrue(scene.caches.isInOutage())
                assertEquals(listOf(Changes(untracked = 1)), scene.newEvents())
                assertBalanced(scene.events)
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a key never refused that does not fit when a failed recovery puts it back counts untracked`(mode: RefusedMode) =
        runTest {
            scene(this, mode).use { scene ->
                scene.goDown()
                scene.invalidate(1)

                recoveryWithTheLimitFilled(scene, InMemoryL2Store.unavailable())

                assertTrue(scene.caches.isInOutage())
                assertEquals(listOf(Changes(untracked = 1)), scene.newEvents())
                assertBalanced(scene.events, neverRefused = mapOf("users" to 1L))
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a reported key refused again by the recovery that no longer fits counts untracked and nothing in refused`(mode: RefusedMode) =
        runTest {
            val hold = Gate()
            val scene = scene(this, mode)
            scene.use {
                scene.env.refusals = 1
                scene.invalidate(1)
                step(1.seconds)
                scene.goDown()
                assertEquals(listOf(Changes(refused = 1, waiting = 1, reason = REFUSAL)), scene.newEvents())
                // The recovery stays before its step 2: 100 000 leftover keys are not needed for this test.
                scene.duringRecovery = { hold.pass() }
                try {
                    recoveryWithTheLimitFilled(scene, InMemoryL2Store.rejected())

                    assertTrue(hold.reached.isCompleted)
                    assertEquals(listOf(Changes(untracked = 1, reason = REFUSAL)), scene.newEvents())
                    assertBalanced(scene.events)
                } finally {
                    hold.release.complete(Unit)
                }
            }
        }

    @Test
    fun `a change whose only problem is its notice counts nothing, also with the limit full`() =
        runTest {
            scene(this, RefusedMode.TIERED).use { scene ->
                scene.fill()
                step(1.seconds)
                val before = scene.events
                scene.env.hub.publishFailure = InMemoryL2Store.unavailable()

                scene.users.invalidate(1)
                step(1.seconds)

                assertTrue(scene.caches.isInOutage(), "the notice got no answer")
                assertEquals(before, scene.events)
                assertEquals(Changes(refused = limit, waiting = limit.toInt(), reason = REFUSAL), total(scene.events))
                assertBalanced(scene.events)
            }
        }

    /** A cache that the instance knows, or no longer knows: it cannot happen through the public API. */
    private class Known : ManagedCache {
        override val name: String = "users"
        override val ttl: Duration = 10.minutes

        override fun clear() = Unit

        override fun entryCount(): Long = 0

        override fun loadsInFlight(): Int = 0

        override fun openMarks(): Int = 0

        override fun hasThreadWaitingForMark(encoded: String): Boolean = false
    }

    private fun TestScope.outageMode(
        env: RefusedEnv,
        listener: RecordingListener,
        scope: CoroutineScope,
        caches: () -> List<ManagedCache>,
    ): OutageMode {
        val runtime = testRuntime(logger = env.logger, listener = listener)
        return OutageMode(
            scope,
            env.l2,
            null,
            "app:",
            { cache, key -> "$cache\n$key" },
            caches,
            Checkpoints.NONE,
            env.logger,
            ticker = runtime.ticker,
            events = runtime.events,
        )
    }

    @Test
    fun `a refused key of a cache that is not known counts refused and untracked`() =
        runTest {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
            val mode = outageMode(env, listener, scope) { emptyList() }

            val thrown = runCatching { mode.deliver("ghost", "1") { throw InMemoryL2Store.rejected() } }
            runCurrent()

            assertTrue(thrown.isFailure)
            assertEquals(
                listOf(Changes(cacheName = "ghost", refused = 1, untracked = 1, reason = REFUSAL)),
                listener.changes.toList(),
            )
            scope.cancel()
        }

    @Test
    fun `a reported key whose cache is not known any more counts untracked`() =
        runTest {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
            var known: List<ManagedCache> = listOf(Known())
            val mode = outageMode(env, listener, scope) { known }
            env.refusals = 2
            runCatching { mode.deliver("users", "1") { env.refuse(L2Op.DELETE) } }
            step(1.seconds)
            known = emptyList()
            mode.enter("TimeoutException")

            step(5.seconds)

            assertEquals(
                listOf(
                    Changes(refused = 1, waiting = 1, reason = REFUSAL),
                    Changes(untracked = 1, reason = REFUSAL),
                ),
                listener.changes.toList(),
            )
            assertBalanced(listener.changes.toList())
            scope.cancel()
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a reported key being recovered and changed again with the limit full counts untracked and stays reported`(mode: RefusedMode) =
        runTest {
            val del = Gate()
            val hold = Gate()
            var held = true
            scene(this, mode).use { scene ->
                scene.refusedAndDown(this)
                scene.env.l2.hook = { op, _ ->
                    if (op == L2Op.DELETE && held) {
                        held = false
                        del.pass()
                    }
                }
                scene.duringRecovery = { hold.pass() }
                try {
                    scene.comeBack()
                    assertTrue(del.reached.isCompleted, "the DEL of the recovery is under way")
                    scene.fill()
                    step(1.seconds)
                    assertEquals(emptyList<Changes>(), scene.newEvents())

                    scene.invalidate(1)
                    step(1.seconds)

                    assertEquals(listOf(Changes(untracked = 1, waiting = 1)), scene.newEvents(), "the change is told")
                    del.release.complete(Unit)
                    step(1.seconds)
                    assertEquals(listOf(Changes(deleted = 1)), scene.newEvents(), "and the key is closed as usual")
                    assertBalanced(scene.events, neverRefused = mapOf("users" to 1L))
                } finally {
                    del.release.complete(Unit)
                    hold.release.complete(Unit)
                }
            }
        }
}
