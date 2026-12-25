// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.time.Duration.Companion.minutes

private const val KEY = "app:users:1"

/**
 * The `SET` of a load against a change of its key in the same instance (§3, §3.2 "A single uncompleted write per key"),
 * with a double that has the order per key of the `RequestLimiter`: the change must be the last one L2 applies.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LoadSetOrderTest {
    internal enum class Mode { REMOTE, TIERED }

    internal enum class Change { WRITE, INVALIDATE, PUT }

    /** An instance over [l2] whose source of truth holds [truth]. */
    private class Env(
        scope: TestScope,
        mode: Mode,
        checkpoints: Checkpoints = Checkpoints.NONE,
    ) {
        val l2 = InMemoryL2Store()
        val logger = CapturingLogger()
        var truth = "old"
        val caches =
            when (mode) {
                Mode.REMOTE -> {
                    scope.remoteCaches(LimitedL2Store(l2), checkpoints = checkpoints, logger = logger)
                }

                Mode.TIERED -> {
                    scope.tieredCaches(
                        LimitedL2Store(l2),
                        InMemoryBusHub().bus(),
                        checkpoints = checkpoints,
                        logger = logger,
                    )
                }
            }
        val users = caches.cache<Long, UserDto>("users", source = { UserDto("$it", truth) }) { ttl = 10.minutes }

        /** The source of truth changes to `new`, and the cache hears of it through [change]. */
        suspend fun apply(change: Change) {
            when (change) {
                Change.WRITE -> {
                    users.write(1) { truth = "new" }
                }

                Change.INVALIDATE -> {
                    truth = "new"
                    users.invalidate(1)
                }

                Change.PUT -> {
                    truth = "new"
                    users.put(1, UserDto("1", "new"))
                }
            }
        }

        /** L2 holds the new value after a `put`, or nothing after the others; it may never hold the old one. */
        fun assertL2AfterTheChange(change: Change) {
            val held = l2.peek(KEY)?.decodeToString()
            if (change == Change.PUT) {
                assertTrue(held != null && "new" in held, "L2 does not hold the value of the put: ${l2.events}")
            } else {
                assertNull(held, "L2 holds the old value after the change: ${l2.events}")
            }
        }

        fun assertNoOutage() {
            assertFalse(caches.isInOutage())
            assertEquals(0, caches.pendingCount())
        }

        val writes: List<String> get() = l2.events.filter { it.startsWith("SET") || it.startsWith("DEL") }

        /** The order of [change] in the events of the double. */
        fun orderOf(change: Change): String = if (change == Change.PUT) "SET $KEY" else "DEL $KEY"
    }

    @ParameterizedTest
    @CsvSource(
        "REMOTE, WRITE",
        "REMOTE, INVALIDATE",
        "REMOTE, PUT",
        "TIERED, WRITE",
        "TIERED, INVALIDATE",
        "TIERED, PUT",
    )
    internal fun `a change that ends after the load checked its mark is not undone by the SET of the load`(
        mode: Mode,
        change: Change,
    ) = runTest {
        val gate = Gate()
        val env = Env(this, mode, Checkpoints(beforeStore = { gate.pass() }))
        env.caches.use {
            val loading = async { env.users.get(1) }
            gate.reached.await()
            env.apply(change)
            gate.release.complete(Unit)
            assertEquals("old", loading.await()?.name, "the load returns what it read")

            env.assertL2AfterTheChange(change)
            val sent = env.writes
            assertEquals("new", env.users.get(1)?.name, "the next get")
            assertEquals(listOf(env.orderOf(change)), sent, "the SET of the old value is not sent")
            env.assertNoOutage()
        }
    }

    @ParameterizedTest
    @CsvSource(
        "REMOTE, WRITE",
        "REMOTE, INVALIDATE",
        "REMOTE, PUT",
        "TIERED, WRITE",
        "TIERED, INVALIDATE",
        "TIERED, PUT",
    )
    internal fun `a change that arrives while the SET of a load is in flight is applied after it`(
        mode: Mode,
        change: Change,
    ) = runTest {
        val env = Env(this, mode)
        val answer = CompletableDeferred<Unit>()
        var held = false
        env.l2.hook = { op, _ ->
            if (op == L2Op.SET && !held) {
                held = true
                answer.await()
            }
        }
        env.caches.use {
            try {
                val loading = async { env.users.get(1) }
                runCurrent()
                assertEquals(listOf("SET-NX $KEY"), env.writes, "the SET of the load is in flight")

                val changing = async { env.apply(change) }
                runCurrent()
                assertEquals(listOf("SET-NX $KEY"), env.writes, "the change is not handed over before it completes")
                assertFalse(changing.isCompleted)

                answer.complete(Unit)
                changing.await()
                loading.await()

                assertEquals(listOf("SET-NX $KEY", env.orderOf(change)), env.writes)
                env.assertL2AfterTheChange(change)
                assertEquals("new", env.users.get(1)?.name, "the next get")
                env.assertNoOutage()
            } finally {
                // A change cannot be cancelled: held, it would keep a failed test from ending.
                answer.complete(Unit)
            }
        }
    }

    @ParameterizedTest
    @CsvSource(
        "REMOTE, WRITE",
        "REMOTE, INVALIDATE",
        "REMOTE, PUT",
        "TIERED, WRITE",
        "TIERED, INVALIDATE",
        "TIERED, PUT",
    )
    internal fun `a load that reaches its SET while a change is under way returns without storing or waiting`(
        mode: Mode,
        change: Change,
    ) = runTest {
        val env = Env(this, mode)
        val answer = CompletableDeferred<Unit>()
        var held = false
        env.l2.hook = { op, _ ->
            if ((op == L2Op.SET || op == L2Op.DELETE) && !held) {
                held = true
                answer.await()
            }
        }
        env.caches.use {
            try {
                val changing = async { env.apply(change) }
                runCurrent()
                assertEquals(listOf(env.orderOf(change)), env.writes, "the change is under way")

                // This load reads its mark after the first drop of the change, so only the key stops its SET.
                val loading = async { env.users.get(1) }
                runCurrent()

                assertTrue(loading.isCompleted, "the get does not wait for the change")
                assertEquals("new", loading.await()?.name)
                assertEquals(listOf(env.orderOf(change)), env.writes, "the SET of the load is not sent")
                assertEquals(0L, env.caches.localEntryCount("users"), "L1 keeps nothing")
                assertEquals(emptyList<String>(), env.logger.messages)
                env.assertNoOutage()

                answer.complete(Unit)
                changing.await()
                env.assertL2AfterTheChange(change)
                assertEquals("new", env.users.get(1)?.name)
                assertEquals(emptyList<String>(), env.logger.messages)
                env.assertNoOutage()
            } finally {
                // A change cannot be cancelled: held, it would keep a failed test from ending.
                answer.complete(Unit)
            }
        }
    }
}
