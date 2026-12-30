// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * §8: an order of a change that fails with something that is not an `L2StoreException` is a refusal too. Its key is
 * left undeleted (pending in an outage) and retried. The caller of `invalidate` and `put` gets a [SmartCacheException],
 * that of a `write` whose block completed gets no error, and an `Error` is thrown as it is.
 */
@Timeout(120)
internal class RefusedChangeFailureTest {
    /** The changes of §3 that order something to Valkey. */
    internal enum class Change { INVALIDATE, WRITE, PUT }

    /** What the order fails with. */
    internal enum class Failure(
        val className: String,
    ) {
        EXCEPTION("IllegalStateException"),
        FOREIGN_CANCELLATION("CancellationException"),
        ERROR("OrderError"),
    }

    internal data class Case(
        val mode: RefusedMode,
        val change: Change,
        val failure: Failure,
    )

    /** No constructor that coroutines could copy it with, so the caller gets this very instance. */
    private class OrderError(
        val id: Int,
    ) : Error("SECRET-ERROR")

    private fun thrownBy(failure: Failure): Throwable =
        when (failure) {
            Failure.EXCEPTION -> IllegalStateException("SECRET-EXCEPTION")
            Failure.FOREIGN_CANCELLATION -> CancellationException("SECRET-CANCELLATION")
            Failure.ERROR -> OrderError(1)
        }

    private suspend fun apply(
        users: SmartCache<Long, UserDto>,
        change: Change,
    ) {
        when (change) {
            Change.INVALIDATE -> users.invalidate(1)
            Change.WRITE -> users.write(1) { }
            Change.PUT -> users.put(1, UserDto("1", "put"))
        }
    }

    private fun Change.op(): L2Op = if (this == Change.PUT) L2Op.SET else L2Op.DELETE

    private suspend fun assertReadsL2(
        env: RefusedEnv,
        users: SmartCache<Long, UserDto>,
        why: String,
    ) {
        val from = env.l2.events.size
        users.get(1)
        assertTrue("GET app:users:1" in env.l2.events.drop(from), "$why: ${env.l2.events.drop(from)}")
    }

    /** What §3.1 gives the caller for [case]. */
    private fun assertOutcome(
        case: Case,
        thrown: Throwable?,
        order: Throwable,
    ) {
        if (case.failure == Failure.ERROR) {
            assertSame(order, thrown, "an Error is thrown as it is")
            return
        }
        val name = case.failure.className
        val expected =
            when (case.change) {
                Change.INVALIDATE -> {
                    SmartCacheException::class.java to "Deleting the value from Valkey failed: $name"
                }

                Change.PUT -> {
                    SmartCacheException::class.java to "Storing the value in Valkey failed: $name"
                }

                Change.WRITE -> {
                    assertNull(thrown, "a write whose block completed returns when Valkey refuses the DEL")
                    return
                }
            }
        assertEquals(expected.first, thrown?.javaClass, "the caller gets ${thrown?.javaClass}")
        assertEquals(expected.second, thrown?.message)
        assertNull(thrown?.cause, "the failure of the order is not attached: its message can hold a key or a value")
    }

    @ParameterizedTest
    @MethodSource("cases")
    internal fun `an order that fails with another throwable leaves the key undeleted and is retried`(case: Case) =
        runTest {
            val env = RefusedEnv()
            val order = thrownBy(case.failure)
            var fail = false
            env.l2.hook = { op, _ ->
                if (fail && op == case.change.op()) {
                    fail = false
                    throw order
                }
            }
            open(env, case.mode).use { caches ->
                val users = caches.users(env, case.mode)
                users.get(1)
                env.version = "new"
                fail = true

                val thrown = runCatching { apply(users, case.change) }.exceptionOrNull()
                runCurrent()
                val from = env.l2.events.size
                val value = users.get(1)
                val read = env.l2.events.drop(from)
                val dels = env.dels(1)
                step(5.seconds - 1.milliseconds)
                val early = env.dels(1) - dels
                step(1.milliseconds)
                val retried = env.dels(1) - dels

                assertAll(
                    { assertOutcome(case, thrown, order) },
                    { assertEquals(UserDto("1", "new"), value, "the old value of Valkey is not served") },
                    { assertEquals(emptyList<String>(), read, "the key is not read from nor written to L2") },
                    { assertEquals(0, early, "no retry before 5 s") },
                    { assertEquals(1, retried, "the DEL is retried at 5 s: ${env.l2.events}") },
                    { assertNull(env.l2.peek("app:users:1"), "the retry removed the old value") },
                    {
                        assertTrue(
                            env.warnings().any { case.failure.className in it && "1 changed keys" in it },
                            "the log tells that it was refused: ${env.logger.messages}",
                        )
                    },
                    { assertFalse("SECRET" in env.logger.text(), env.logger.text()) },
                )
                assertReadsL2(env, users, why = "the retry settled the key")
            }
        }

    /** The order was given in normal mode and fails once a read found the outage. */
    @ParameterizedTest
    @MethodSource("cases")
    internal fun `an order that fails with another throwable in an outage leaves the key pending`(case: Case) =
        runTest {
            val env = RefusedEnv()
            val order = thrownBy(case.failure)
            val gate = Gate()
            var fail = false
            env.l2.hook = { op, _ ->
                if (fail && op == case.change.op()) {
                    fail = false
                    gate.pass()
                    throw order
                }
            }
            open(env, case.mode).use { caches ->
                val users = caches.users(env, case.mode)
                users.get(1)
                env.version = "new"
                fail = true
                val changing = async { runCatching { apply(users, case.change) } }
                try {
                    runCurrent()
                    assertTrue(gate.reached.isCompleted, "the order is under way")
                    env.l2.failAll(L2Op.GET)
                    env.l2.failAll(L2Op.PROBE)
                    users.get(2)
                    assertTrue(caches.isInOutage())

                    gate.release.complete(Unit)
                    runCurrent()
                    val thrown = changing.await().exceptionOrNull()
                    val pending = caches.pendingCount()
                    val dels = env.dels(1)
                    env.l2.recover()
                    step(5.seconds)

                    assertAll(
                        { assertOutcome(case, thrown, order) },
                        { assertEquals(1, pending, "the key is pending") },
                        { assertFalse(caches.isInOutage()) },
                        { assertEquals(1, env.dels(1) - dels, "the recovery deletes it: ${env.l2.events}") },
                        { assertNull(env.l2.peek("app:users:1"), "the old value is gone") },
                        { assertFalse("SECRET" in env.logger.text(), env.logger.text()) },
                    )
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    @Test
    fun `a write whose block failed gives its error with the failure of the order suppressed, as a refusal`() =
        runTest {
            for (mode in MODES) {
                val env = RefusedEnv()
                var fail = false
                env.l2.hook = { op, _ -> if (fail && op == L2Op.DELETE) throw CancellationException("SECRET") }
                open(env, mode).use { caches ->
                    val users = caches.users(env, mode)
                    users.get(1)
                    fail = true
                    val block = UnsupportedOperationException("block")

                    val thrown = runCatching { users.write(1) { throw block } }.exceptionOrNull()
                    fail = false

                    assertEquals(block.javaClass, thrown?.javaClass, "$mode")
                    val suppressed = thrown!!.suppressed.ifEmpty { thrown.cause?.suppressed ?: emptyArray() }
                    assertEquals(
                        listOf("SmartCacheException: Deleting the value from Valkey failed: CancellationException"),
                        suppressed.map { "${it.javaClass.simpleName}: ${it.message}" },
                        "$mode",
                    )
                    val dels = env.dels(1)
                    step(5.seconds)
                    assertEquals(dels + 1, env.dels(1), "$mode: the DEL is retried")
                }
            }
        }

    internal companion object {
        private val MODES = listOf(RefusedMode.REMOTE, RefusedMode.TIERED)

        @JvmStatic
        fun cases(): List<Case> =
            MODES.flatMap { mode ->
                Change.entries.flatMap { change -> Failure.entries.map { Case(mode, change, it) } }
            }
    }
}
