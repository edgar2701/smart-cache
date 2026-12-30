// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.ValueCodec
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What each operation reports and gives its caller, and what reports nothing. */
@Timeout(120)
internal class RefusedEventsOperationsTest {
    private fun scenario(
        mode: RefusedMode,
        body: suspend TestScope.(EventsScene) -> Unit,
    ) = runTest {
        EventsScene(this, mode).use { scene ->
            body(scene)
            assertBalanced(scene.events)
        }
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `invalidate and put report the refusal and still throw`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.env.refusals = 1
            scene.env.setRefusals = 1

            val invalidated = assertThrowsSuspend<SmartCacheException> { scene.users.invalidate(1) }
            val put = assertThrowsSuspend<SmartCacheException> { scene.users.put(2, UserDto("2", "put")) }
            step(1.seconds)

            assertEquals(SmartCacheException::class.java, invalidated.javaClass)
            assertEquals(SmartCacheException::class.java, put.javaClass)
            assertEquals(Changes(refused = 2, waiting = 2, reason = REFUSAL), total(scene.events))
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `write reports the refusal of each key and still throws InvalidationFailedException`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.env.refusals = 3

            assertThrowsSuspend<InvalidationFailedException> { scene.users.write(1, 2, 3) { "saved" } }
            step(1.seconds)

            assertEquals(Changes(refused = 3, waiting = 3, reason = REFUSAL), total(scene.events))
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a value that cannot be encoded reports nothing`(mode: RefusedMode) =
        runTest {
            val failing =
                object : ValueCodec<Any> {
                    override fun encode(value: Any): ByteArray = throw IllegalStateException("SECRET")

                    override fun decode(bytes: ByteArray): Any = throw IllegalStateException("SECRET")
                }
            EventsScene(this, mode, codecFactory = { failing }).use { scene ->
                assertThrowsSuspend<SmartCacheException> { scene.users.put(1, UserDto("1", "put")) }
                step(2.minutes)

                assertEquals(emptyList<Changes>(), scene.events)
                assertFalse(scene.env.warnings().any { "In the last minute" in it }, scene.env.logger.text())
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `loads whose GET or SET Valkey refuses report nothing`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.env.setRefusals = 1
            scene.users.get(1)
            scene.env.l2.failAll(L2Op.GET, InMemoryL2Store.rejected())
            scene.users.get(2)
            step(2.minutes)

            assertEquals(emptyList<Changes>(), scene.events)
            assertFalse(scene.env.warnings().any { "In the last minute" in it }, scene.env.logger.text())
        }

    @Test
    fun `a refused notice alone reports nothing`() =
        scenario(RefusedMode.TIERED) { scene ->
            scene.env.hub.publishFailure = InMemoryL2Store.rejected()

            scene.users.invalidate(1)
            scene.users.put(2, UserDto("2", "put"))
            scene.users.write(3) { }
            step(2.minutes)

            assertEquals(emptyList<Changes>(), scene.events)
            assertFalse(scene.env.warnings().any { "In the last minute" in it }, scene.env.logger.text())
        }

    internal enum class Operation { INVALIDATE, WRITE, PUT }

    internal data class Case(
        val mode: RefusedMode,
        val operation: Operation,
        val className: String,
    )

    private class OrderError : Error("SECRET")

    private fun thrownBy(className: String): Throwable =
        when (className) {
            "IllegalStateException" -> IllegalStateException("SECRET")
            "CancellationException" -> CancellationException("SECRET")
            else -> OrderError()
        }

    @ParameterizedTest
    @MethodSource("cases")
    internal fun `an order that fails with another throwable is reported as a refusal with its class name`(case: Case) =
        scenario(case.mode) { scene ->
            var fail = true
            scene.env.l2.hook = { op, _ ->
                if (fail && (op == L2Op.DELETE || op == L2Op.SET)) {
                    fail = false
                    throw thrownBy(case.className)
                }
            }

            runCatching {
                when (case.operation) {
                    Operation.INVALIDATE -> scene.users.invalidate(1)
                    Operation.WRITE -> scene.users.write(1) { }
                    Operation.PUT -> scene.users.put(1, UserDto("1", "put"))
                }
            }

            assertEquals(listOf(Changes(refused = 1, waiting = 1, reason = case.className)), scene.newEvents())
            step(5.seconds)
            assertEquals(listOf(Changes(deleted = 1)), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `neither the events nor the log lines hold keys or values`(mode: RefusedMode) =
        runTest {
            EventsScene(this, mode).use { scene ->
                val texts =
                    scene.caches.cache<String, UserDto>("texts", source = { UserDto(it, "SECRET-VALUE") }) { ttl = 10.minutes }
                texts.get("SECRET-KEY-1")
                scene.env.refusals = Int.MAX_VALUE
                scene.env.setRefusals = Int.MAX_VALUE

                runCatching { texts.invalidate("SECRET-KEY-1") }
                runCatching { texts.put("SECRET-KEY-2", UserDto("2", "SECRET-VALUE")) }
                runCatching { texts.write("SECRET-KEY-3") { } }
                step(2.minutes)
                scene.caches.close()

                assertTrue(scene.events.isNotEmpty(), "something was reported")
                assertTrue(scene.env.warnings().any { "In the last minute" in it }, scene.env.logger.text())
                assertFalse("SECRET" in scene.events.toString(), scene.events.toString())
                assertFalse("SECRET" in scene.env.logger.text(), scene.env.logger.text())
            }
        }

    internal companion object {
        @JvmStatic
        fun cases(): List<Case> =
            listOf(RefusedMode.TIERED, RefusedMode.REMOTE).flatMap { mode ->
                Operation.entries.flatMap { operation ->
                    listOf("IllegalStateException", "CancellationException", "OrderError").map { Case(mode, operation, it) }
                }
            }
    }
}
