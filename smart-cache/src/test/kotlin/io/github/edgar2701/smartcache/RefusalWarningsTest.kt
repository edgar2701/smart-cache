// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Task 10.5, point 4: the loads log a refusal of Valkey at most once per minute for each operation (read or store) and
 * class name, with the number of lines omitted. The time is that of the `Ticker` of the instance.
 */
class RefusalWarningsTest {
    private class Env(
        scope: TestScope,
        mode: RefusedMode,
    ) {
        val l2 = InMemoryL2Store()
        val logger = CapturingLogger()
        private val caches =
            if (mode == RefusedMode.TIERED) {
                scope.tieredCaches(l2, InMemoryBusHub().bus(), logger = logger)
            } else {
                scope.remoteCaches(l2, logger = logger)
            }
        private val source = CountingSource()
        private val users =
            caches.cache<Long, UserDto>("users", source = source::invoke) {
                ttl = 60.minutes
            }
        private var next = 0L

        /** [count] loads, each of a key not seen before. */
        suspend fun load(count: Int = 1) {
            repeat(count) {
                val key = ++next
                assertEquals(UserDto("$key", "name-$key"), users.get(key), "the source answers")
            }
        }

        fun refuse(
            op: L2Op,
            reason: String = "RequestException",
        ) {
            l2.failAll(op, InMemoryL2Store.rejected(reason))
        }

        val warnings: List<String> get() = logger.messages.filter { it.startsWith("WARNING") }

        fun close() {
            assertFalse(caches.isInOutage(), "a refusal is not outage mode")
            caches.close()
        }
    }

    private fun check(
        mode: RefusedMode,
        block: suspend TestScope.(Env) -> Unit,
    ) = runTest {
        val env = Env(this, mode)
        try {
            block(env)
        } finally {
            env.close()
        }
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    internal fun `many refused reads in a minute log one line`(mode: RefusedMode) =
        check(mode) { env ->
            env.refuse(L2Op.GET)

            env.load(10)

            assertEquals(1, env.warnings.size, env.warnings.toString())
            assertTrue("RequestException" in env.warnings.single(), env.warnings.single())
            assertFalse(env.logger.text().contains("app:users"), env.logger.text())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    internal fun `many refused stores in a minute log one line`(mode: RefusedMode) =
        check(mode) { env ->
            env.refuse(L2Op.SET)

            env.load(10)

            assertEquals(1, env.warnings.size, env.warnings.toString())
            assertTrue("RequestException" in env.warnings.single(), env.warnings.single())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    internal fun `the next line comes after a minute and says how many were omitted`(mode: RefusedMode) =
        check(mode) { env ->
            env.refuse(L2Op.GET)
            env.load(10)

            advanceTimeBy(60.seconds - 1.milliseconds)
            env.load()
            assertEquals(1, env.warnings.size, "not before a minute: ${env.warnings}")
            advanceTimeBy(2.milliseconds)
            env.load()

            assertEquals(2, env.warnings.size, env.warnings.toString())
            assertTrue(Regex("\\b10\\b").containsMatchIn(env.warnings[1]), "10 omitted: ${env.warnings[1]}")

            // The count starts again after each line.
            env.load(3)
            advanceTimeBy(61.seconds)
            env.load()
            assertEquals(3, env.warnings.size, env.warnings.toString())
            assertTrue(Regex("\\b3\\b").containsMatchIn(env.warnings[2]), "3 omitted: ${env.warnings[2]}")
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    internal fun `reads and stores are limited separately`(mode: RefusedMode) =
        check(mode) { env ->
            env.refuse(L2Op.GET)
            env.refuse(L2Op.SET)

            env.load(5)

            assertEquals(2, env.warnings.size, "one line for the reads and one for the stores: ${env.warnings}")
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    internal fun `each class name has its own line`(mode: RefusedMode) =
        check(mode) { env ->
            env.refuse(L2Op.GET, "RequestException")
            env.load(3)
            env.refuse(L2Op.GET, "ExecAbortException")
            env.load(3)

            assertEquals(2, env.warnings.size, env.warnings.toString())
            assertTrue("RequestException" in env.warnings[0], env.warnings[0])
            assertTrue("ExecAbortException" in env.warnings[1], env.warnings[1])
        }
}
