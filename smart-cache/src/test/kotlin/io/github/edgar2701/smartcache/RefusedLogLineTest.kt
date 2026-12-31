// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.OutageLimits
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The line of the refused changes: one minute after the first count that no line has told, with or without a listener. */
@Timeout(300)
internal class RefusedLogLineTest {
    internal data class Case(
        val mode: RefusedMode,
        val listener: Boolean,
    )

    private fun line(
        refused: Long,
        untracked: Long = 0,
        cache: String = "users",
    ): String =
        "WARNING In the last minute Valkey refused $refused changed keys of the cache $cache, and $untracked changes " +
            "are not tracked: it may keep their old values until ttl"

    private fun EventsScene.lines(): List<String> = env.warnings().filter { "In the last minute" in it }

    private fun scenario(
        case: Case,
        body: suspend TestScope.(EventsScene) -> Unit,
    ) = runTest {
        EventsScene(this, case.mode, withListener = case.listener, wrapStore = ::FillerStore, wrapBus = ::FillerBus)
            .use { body(it) }
    }

    @ParameterizedTest
    @MethodSource("cases")
    internal fun `the line comes a minute after the first refusal, once, and not before`(case: Case) =
        scenario(case) { scene ->
            scene.env.refusals = Int.MAX_VALUE
            scene.invalidate(1)
            step(30.seconds)
            scene.invalidate(2)
            step(30.seconds - 1.milliseconds)
            assertEquals(emptyList<String>(), scene.lines())

            step(1.milliseconds)

            assertEquals(listOf(line(2)), scene.lines(), scene.env.logger.text())
            step(5.minutes)
            assertEquals(listOf(line(2)), scene.lines(), "refused retries count nothing")
        }

    @ParameterizedTest
    @MethodSource("cases")
    internal fun `what comes after a line is told a minute after it, so no tail is lost`(case: Case) =
        scenario(case) { scene ->
            scene.env.refusals = Int.MAX_VALUE
            scene.invalidate(1)
            step(61.seconds)
            assertEquals(listOf(line(1)), scene.lines())

            scene.invalidate(2)
            step(60.seconds - 1.milliseconds)
            assertEquals(listOf(line(1)), scene.lines())
            step(1.milliseconds)

            assertEquals(listOf(line(1), line(1)), scene.lines(), scene.env.logger.text())
        }

    @ParameterizedTest
    @MethodSource("cases")
    internal fun `each cache has its line`(case: Case) =
        scenario(case) { scene ->
            scene.env.refusals = Int.MAX_VALUE
            val orders = scene.cache("orders")
            scene.invalidate(1)
            scene.invalidate(2)
            scene.invalidate(1, orders)

            step(60.seconds)

            assertEquals(listOf(line(1, cache = "orders"), line(2)), scene.lines().sortedBy { "cache users" in it })
        }

    @ParameterizedTest
    @MethodSource("cases")
    internal fun `deleted and expired keys do not start a minute`(case: Case) =
        scenario(case) { scene ->
            var refuseFirst = true
            scene.env.l2.hook = { op, key ->
                if (op == L2Op.DELETE && (key == "app:users:2" || refuseFirst)) throw InMemoryL2Store.rejected()
            }
            scene.invalidate(1)
            scene.invalidate(2)
            step(60.seconds)
            assertEquals(listOf(line(2)), scene.lines())

            // Key 1 is deleted by the next retry, and key 2 expires 10 minutes after its refusal.
            refuseFirst = false
            step(20.minutes)

            assertEquals(null, scene.env.l2.peek("app:users:1"))
            assertTrue(scene.env.warnings().any { "The ttl of 1 keys passed" in it }, scene.env.logger.text())
            assertEquals(listOf(line(2)), scene.lines(), scene.env.logger.text())
        }

    @ParameterizedTest
    @MethodSource("cases")
    internal fun `an untracked change alone starts a minute`(case: Case) =
        scenario(case) { scene ->
            scene.goDown()
            for (key in FILLER until FILLER + OutageLimits.PENDING_LIMIT) scene.invalidate(key)
            step(60.seconds)
            assertEquals(emptyList<String>(), scene.lines(), "pending keys are not refused")

            scene.invalidate(1)
            step(60.seconds)

            assertEquals(listOf(line(0, untracked = 1)), scene.lines(), scene.env.logger.text())
        }

    @ParameterizedTest
    @MethodSource("cases")
    internal fun `close writes no line of the refused changes`(case: Case) =
        scenario(case) { scene ->
            scene.env.refusals = Int.MAX_VALUE
            scene.invalidate(1)

            scene.caches.close()
            step(5.minutes)

            assertEquals(emptyList<String>(), scene.lines())
        }

    internal companion object {
        @JvmStatic
        fun cases(): List<Case> = listOf(RefusedMode.TIERED, RefusedMode.REMOTE).flatMap { listOf(Case(it, true), Case(it, false)) }
    }
}
