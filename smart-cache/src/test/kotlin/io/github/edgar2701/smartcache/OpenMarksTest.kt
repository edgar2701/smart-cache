// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.ValueCodec
import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.util.concurrent.Executor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val LOADS = 10_000

/** §3: each load, and each `put` that may store in memory, closes its mark when it ends, however it ends. */
class OpenMarksTest {
    /** How a load of the 10 000 ends. */
    private enum class End { VALUE, NULL, FAILURE, TIMEOUT, CALLER_CANCELLED }

    private fun endOf(index: Int): End = End.values()[index % End.values().size]

    @ParameterizedTest
    @EnumSource(MarksMode::class)
    internal fun `a load holds the mark of its key until it ends`(mode: MarksMode) =
        runTest {
            val gate = Gate()
            val env = MarksEnv(this, mode, Checkpoints(afterSource = { gate.pass() }))
            env.caches.use {
                val loading = async { env.texts.get("k") }
                gate.reached.await()
                assertEquals(1, env.openMarks, "during the load")
                gate.release.complete(Unit)
                loading.await()

                assertEquals(0, env.openMarks, "after the load")
            }
        }

    @ParameterizedTest
    @EnumSource(MarksMode::class)
    internal fun `no mark stays open after 10 000 loads that end in every way`(mode: MarksMode) =
        runTest {
            val go = CompletableDeferred<Unit>()
            val env = MarksEnv(this, mode)
            env.answer = { key ->
                go.await()
                when (endOf(key.toInt())) {
                    End.VALUE, End.CALLER_CANCELLED -> "value"
                    End.NULL -> null
                    End.FAILURE -> throw IllegalStateException("source failed")
                    End.TIMEOUT -> awaitCancellation()
                }
            }
            env.caches.use {
                val gets = (0 until LOADS).map { async { runCatching { env.texts.get(it.toString()) } } }
                runCurrent()
                assertEquals(LOADS, env.openMarks, "one key with a mark per load under way")

                gets.filterIndexed { index, _ -> endOf(index) == End.CALLER_CANCELLED }.forEach { it.cancel() }
                runCurrent()
                go.complete(Unit)
                runCurrent()
                advanceTimeBy(11.seconds)
                runCurrent()
                val results = gets.filterIndexed { index, _ -> endOf(index) != End.CALLER_CANCELLED }.map { it.await() }

                val perEnd = LOADS / End.values().size
                assertEquals(perEnd, results.count { it.exceptionOrNull() is LoadTimeoutException }, "expired")
                assertEquals(perEnd, results.count { it.exceptionOrNull() is IllegalStateException }, "failed")
                assertEquals(0, env.caches.loadsInFlight("texts"))
                assertEquals(0, env.openMarks, "marks left open")
            }
        }

    @ParameterizedTest
    @EnumSource(MarksMode::class)
    internal fun `a load that expires while its source ignores cancellation holds no mark, before or after the source returns`(
        mode: MarksMode,
    ) = runTest {
        val held = CompletableDeferred<Unit>()
        val env = MarksEnv(this, mode)
        env.answer = {
            withContext(NonCancellable) { held.await() }
            "late"
        }
        env.caches.use {
            try {
                val loading = async { runCatching { env.texts.get("k") } }
                runCurrent()
                assertEquals(1, env.openMarks, "during the load")
                advanceTimeBy(11.seconds)
                runCurrent()
                assertTrue(loading.await().exceptionOrNull() is LoadTimeoutException)
                assertEquals(0, env.openMarks, "after loadTimeout, with the source still running")

                held.complete(Unit)
                runCurrent()
                assertEquals(0, env.openMarks, "after the source returned")
            } finally {
                held.complete(Unit)
            }
        }
    }

    @ParameterizedTest
    @CsvSource("TIERED, true", "TIERED, false", "REMOTE, true", "REMOTE, false")
    internal fun `a put whose caller is cancelled while its SET is held closes its mark when the SET ends`(
        mode: MarksMode,
        answered: Boolean,
    ) = runTest {
        val gate = Gate()
        val env = MarksEnv(this, mode)
        env.l2.hook = { op, _ -> if (op == L2Op.SET) gate.pass() }
        if (!answered) {
            env.l2.failAll(L2Op.SET)
            env.l2.failAll(L2Op.PROBE)
        }
        env.caches.use {
            try {
                val putting = async { env.texts.put("k", "put") }
                gate.reached.await()
                assertEquals(1, env.openMarks, "during the put")
                putting.cancel()
                runCurrent()
                gate.release.complete(Unit)
                runCurrent()

                assertEquals(0, env.openMarks, "after the SET")
                if (!answered) {
                    // The order outlives its caller and still needs the mark to keep the value in memory.
                    assertTrue(env.caches.isInOutage())
                    assertEquals("put", env.texts.get("k"), "the value of the put was not kept in memory")
                    assertEquals(0, env.calls("k"))
                }
            } finally {
                gate.release.complete(Unit)
            }
        }
    }

    @ParameterizedTest
    @CsvSource("TIERED, true", "TIERED, false", "REMOTE, true", "REMOTE, false")
    internal fun `a put of an outage whose caller is cancelled closes its mark`(
        mode: MarksMode,
        beforeNote: Boolean,
    ) = runTest {
        val gate = Gate()
        val checkpoints =
            if (beforeNote) {
                Checkpoints(beforeNotePending = { if (it == "k") gate.pass() })
            } else {
                Checkpoints(beforeLocalStore = { if (it == "k") gate.pass() })
            }
        val env = MarksEnv(this, mode, checkpoints)
        env.caches.use {
            env.enterOutage()
            val putting = async { env.texts.put("k", "put") }
            gate.reached.await()
            assertEquals(1, env.openMarks, "during the put")
            putting.cancel()
            runCurrent()

            assertEquals(0, env.openMarks, "after the cancellation")
        }
    }

    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a put that Valkey refuses closes its mark`(mode: MarksMode) =
        runTest {
            val setGate = Gate()
            val loadGate = Gate()
            val env = MarksEnv(this, mode, Checkpoints(afterSource = { loadGate.pass() }))
            env.l2.hook = { op, key -> if (op == L2Op.SET && key == "app:texts:k") setGate.pass() }
            env.l2.failAll(L2Op.SET, InMemoryL2Store.rejected())
            env.caches.use {
                try {
                    val loading = async { env.texts.get("j") }
                    loadGate.reached.await()
                    val putting = async { runCatching { env.texts.put("k", "put") } }
                    setGate.reached.await()
                    assertEquals(2, env.openMarks, "the keys of the load and of the put")
                    setGate.release.complete(Unit)
                    assertTrue(putting.await().exceptionOrNull() is SmartCacheException)
                    assertEquals(1, env.openMarks, "only the key of the load")
                    loadGate.release.complete(Unit)
                    loading.await()

                    assertEquals(0, env.openMarks)
                } finally {
                    setGate.release.complete(Unit)
                    loadGate.release.complete(Unit)
                }
            }
        }

    /** Fails to encode the value `bad`. */
    private class FailingCodec(
        private val inner: ValueCodec<Any>,
    ) : ValueCodec<Any> {
        override fun encode(value: Any): ByteArray {
            check(value != "bad") { "cannot encode" }
            return inner.encode(value)
        }

        override fun decode(bytes: ByteArray): Any = inner.decode(bytes)
    }

    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a put of a value that cannot be encoded leaves no mark open`(mode: MarksMode) =
        runTest {
            val gate = Gate()
            val env =
                MarksEnv(
                    this,
                    mode,
                    Checkpoints(afterSource = { gate.pass() }),
                    codecFactory = { FailingCodec(valueCodecFor<Any>(it)) },
                )
            env.caches.use {
                val loading = async { env.texts.get("j") }
                gate.reached.await()
                assertThrowsSuspend<SmartCacheException> { env.texts.put("k", "bad") }
                assertEquals(1, env.openMarks, "only the key of the load")
                gate.release.complete(Unit)
                loading.await()

                assertEquals(0, env.openMarks)
            }
        }

    /** Like `remoteCaches` and `tieredCaches`, but `close()` does not wait for the orders under way. */
    private fun TestScope.closingCaches(
        mode: MarksMode,
        l2: InMemoryL2Store,
        hub: InMemoryBusHub,
    ): SmartCaches {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val runtime =
            CacheRuntime(
                ticker = Ticker { testScheduler.currentTime * 1_000_000L },
                dispatcher = testDispatcher,
                executor = Executor { it.run() },
                timerDispatcher = testDispatcher,
                logger = CapturingLogger(),
                closeWait = Duration.ZERO,
            )
        return SmartCaches(runtime, l2, "app", bus = if (mode == MarksMode.TIERED) hub.bus() else null)
    }

    @ParameterizedTest
    @EnumSource(MarksMode::class)
    internal fun `close with a load and a put under way leaves no mark open once they end`(mode: MarksMode) =
        runTest {
            val gate = Gate()
            val never = CompletableDeferred<Unit>()
            val l2 = InMemoryL2Store()
            val hub = InMemoryBusHub()
            val env =
                MarksEnv(this, mode, l2 = l2, hub = hub, build = {
                    if (mode == MarksMode.LOCAL) localCaches() else closingCaches(mode, l2, hub)
                })
            env.answer = {
                never.await()
                "never"
            }
            l2.hook = { op, _ -> if (op == L2Op.SET) gate.pass() }
            try {
                val loading = async { runCatching { env.texts.get("j") } }
                runCurrent()
                // A `put` of `local` is over when it returns: only the other modes can have one under way.
                val putting = if (mode == MarksMode.LOCAL) null else async { runCatching { env.texts.put("k", "put") } }
                putting?.let { gate.reached.await() }
                assertEquals(if (putting == null) 1 else 2, env.openMarks, "under way")

                env.caches.close()
                runCurrent()
                gate.release.complete(Unit)
                loading.await()
                putting?.await()
                runCurrent()

                assertEquals(0, env.openMarks, "after both ended")
            } finally {
                gate.release.complete(Unit)
                env.caches.close()
            }
        }
}
