// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import kotlin.time.Duration.Companion.seconds

/**
 * Task 10.5, point 6: when `loadTimeout` expires only the mark of the expired load changes, not that of a newer load or
 * of a `put` of the same key. `loadTimeout` is 10 s ([MarksEnv]).
 */
class ExpiredLoadMarksTest {
    /** The first query of `k` never answers; the second waits at [second]. */
    private fun MarksEnv.hangFirst(second: Gate) {
        answer = { key ->
            if (key == "k" && calls(key) == 1) CompletableDeferred<Unit>().await()
            if (key == "k" && calls(key) == 2) second.pass()
            "source-$key"
        }
    }

    /**
     * A load of `k` detached by an invalidate, and a newer one started 5 s later that is still under way when the first
     * expires.
     */
    private suspend fun TestScope.newerLoadSurvives(env: MarksEnv) {
        val second = Gate()
        env.hangFirst(second)
        val expired = async { runCatching { env.texts.get("k") } }
        runCurrent()
        advanceTimeBy(5.seconds)
        env.texts.invalidate("k")
        val newer = async { runCatching { env.texts.get("k") } }
        second.reached.await()

        advanceTimeBy(6.seconds)
        runCurrent()
        assertTrue(expired.await().exceptionOrNull() is LoadTimeoutException, "the first load expired")
        second.release.complete(Unit)
        assertEquals("source-k", newer.await().getOrThrow())
    }

    @ParameterizedTest
    @EnumSource(MarksMode::class)
    internal fun `an expired load does not discard a newer load of the same key`(mode: MarksMode) =
        runTest {
            val env = MarksEnv(this, mode)
            env.caches.use {
                newerLoadSurvives(env)

                if (mode != MarksMode.LOCAL) assertNotNull(env.l2.peek("app:texts:k"), "L2 holds the value: ${env.l2.events}")
                val gets = env.l2.gets
                assertEquals("source-k", env.texts.get("k"))
                assertEquals(2, env.calls("k"), "the newer load stored nothing: the source was queried again")
                if (mode != MarksMode.REMOTE) assertEquals(gets, env.l2.gets, "the value is in memory")
            }
        }

    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `during an outage an expired load does not discard a newer load of the same key`(mode: MarksMode) =
        runTest {
            val env = MarksEnv(this, mode)
            env.caches.use {
                env.enterOutage()
                newerLoadSurvives(env)

                assertEquals("source-k", env.texts.get("k"))
                assertEquals(2, env.calls("k"), "the newer load kept nothing in memory")
            }
        }

    /** The `put` of `k` is held while a load that it detached expires. */
    private suspend fun TestScope.putSurvives(
        env: MarksEnv,
        atPut: Gate,
    ) {
        // Released already: a new query answers, so a value that was not kept shows as such.
        env.hangFirst(Gate().apply { release.complete(Unit) })
        val expired = async { runCatching { env.texts.get("k") } }
        runCurrent()
        val putting = async { runCatching { env.texts.put("k", "put") } }
        atPut.reached.await()

        advanceTimeBy(11.seconds)
        runCurrent()
        assertTrue(expired.await().exceptionOrNull() is LoadTimeoutException, "the load expired")
        atPut.release.complete(Unit)
        putting.await().getOrThrow()

        assertTrue(env.caches.isInOutage())
        assertEquals("put", env.texts.get("k"), "the value of the put was not kept in memory")
        assertEquals(1, env.calls("k"), "no new query of the source")
    }

    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `an expired load does not discard a put of the same key whose SET gets no answer`(mode: MarksMode) =
        runTest {
            val atPut = Gate()
            val env = MarksEnv(this, mode)
            env.l2.hook = { op, _ -> if (op == L2Op.SET) atPut.pass() }
            env.l2.failAll(L2Op.SET)
            env.l2.failAll(L2Op.PROBE)
            env.caches.use {
                try {
                    putSurvives(env, atPut)
                } finally {
                    atPut.release.complete(Unit)
                }
            }
        }

    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `an expired load does not discard a put of the same key made during an outage`(mode: MarksMode) =
        runTest {
            val atPut = Gate()
            val env = MarksEnv(this, mode, Checkpoints(beforeNotePending = { atPut.pass() }))
            env.caches.use {
                try {
                    env.enterOutage()
                    putSurvives(env, atPut)
                } finally {
                    atPut.release.complete(Unit)
                }
            }
        }

    /** Guard: the expired load itself still stores nothing, also if its source answers later. */
    @ParameterizedTest
    @EnumSource(MarksMode::class)
    internal fun `an expired load whose source answers late stores nothing`(mode: MarksMode) =
        runTest {
            val late = Gate()
            val env = MarksEnv(this, mode)
            env.answer = { _ ->
                if (env.calls("k") == 1) {
                    withContext(NonCancellable) { late.pass() }
                    "late"
                } else {
                    "fresh"
                }
            }
            env.caches.use {
                val expired = async { runCatching { env.texts.get("k") } }
                late.reached.await()
                advanceTimeBy(11.seconds)
                runCurrent()
                assertTrue(expired.await().exceptionOrNull() is LoadTimeoutException)

                late.release.complete(Unit)
                runCurrent()

                assertNull(env.l2.peek("app:texts:k"), "nothing in L2")
                assertEquals("fresh", env.texts.get("k"), "nothing in memory")
            }
        }
}
