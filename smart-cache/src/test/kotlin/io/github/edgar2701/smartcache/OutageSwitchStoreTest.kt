// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.RecoveryStep
import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Delay
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

/** The loads go to [test], or each to a thread of its own while [onThreads]. Delays stay virtual. */
@OptIn(InternalCoroutinesApi::class)
private class LoadDispatcher(
    private val test: CoroutineDispatcher,
) : CoroutineDispatcher(),
    Delay by (test as Delay) {
    @Volatile var onThreads = false

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        if (onThreads) thread(isDaemon = true) { block.run() } else test.dispatch(context, block)
    }
}

/** Only so that a broken test fails instead of hanging; it is never what the test waits for. */
private const val SAFETY_SECONDS = 30L

/**
 * Task 10.5, point 1: a load that opened its mark after step 2 of the recovery stores in memory only if, in the step
 * where it checks the mark, the instance is still in outage mode or its key is undeleted.
 */
class OutageSwitchStoreTest {
    /** Like [MarksEnv], but its loads go to [loads] and its timers to [timers]. */
    private fun TestScope.envWithLoadsOn(
        loads: LoadDispatcher,
        timers: CoroutineDispatcher,
        mode: MarksMode,
        checkpoints: Checkpoints,
    ): MarksEnv {
        val l2 = InMemoryL2Store()
        val hub = InMemoryBusHub()
        val runtime =
            CacheRuntime(
                ticker = Ticker { testScheduler.currentTime * 1_000_000L },
                dispatcher = loads,
                executor = Executor { it.run() },
                checkpoints = checkpoints,
                timerDispatcher = timers,
                logger = CapturingLogger(),
            )
        return MarksEnv(this, mode, l2 = l2, hub = hub, build = {
            if (mode == MarksMode.TIERED) {
                SmartCaches(runtime, l2, "app", { valueCodecFor<Any>(it) }, hub.bus(), "this-instance", null)
            } else {
                SmartCaches(runtime, l2, "app", { valueCodecFor<Any>(it) })
            }
        })
    }

    /** A load of `k` started right before [at], and held after it read its mark and before it stores in memory. */
    private class Held(
        scope: TestScope,
        mode: MarksMode,
        at: RecoveryStep,
    ) {
        val gate = Gate()
        lateinit var loading: Deferred<Result<String?>>
        val env: MarksEnv =
            MarksEnv(
                scope,
                mode,
                Checkpoints(
                    beforeLocalStore = { if (it == "k") gate.pass() },
                    beforeRecoveryStep = { step ->
                        if (step == at) {
                            loading = scope.async { runCatching { env.texts.get("k") } }
                            gate.reached.await()
                        }
                    },
                ),
            )
    }

    private fun TestScope.recover(env: MarksEnv) {
        env.l2.recover()
        advanceTimeBy(5.seconds)
        runCurrent()
    }

    private val MarksEnv.entries: Long get() = caches.localEntryCount("texts")

    @ParameterizedTest
    @CsvSource("TIERED, CLEAR_MEMORY", "TIERED, SWITCH", "REMOTE, CLEAR_MEMORY", "REMOTE, SWITCH")
    internal fun `a load started after the marks were changed stores nothing once the instance is back to normal`(
        mode: MarksMode,
        at: RecoveryStep,
    ) = runTest {
        val held = Held(this, mode, at)
        val env = held.env
        env.caches.use {
            try {
                env.enterOutage()
                recover(env)
                assertFalse(env.caches.isInOutage())

                held.gate.release.complete(Unit)
                assertEquals("source-k", held.loading.await().getOrThrow(), "the caller still gets the loaded value")

                assertNull(env.l2.peek("app:texts:k"), "L2 does not hold the value of the outage")
                assertEquals(0L, env.entries, "the value of the outage was kept in memory in normal mode")
                if (mode == MarksMode.REMOTE) env.enterOutage()
                env.answer = { "newer" }
                assertEquals("newer", env.texts.get("k"), "the value of the outage was served")
            } finally {
                held.gate.release.complete(Unit)
            }
        }
    }

    /** The load begins and stores after the memory was emptied, with the instance still down. */
    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a load that stores after the memory was emptied and before the switch leaves nothing in memory`(mode: MarksMode) =
        runTest {
            lateinit var env: MarksEnv
            var loaded: String? = null
            env =
                MarksEnv(
                    this,
                    mode,
                    Checkpoints(beforeRecoveryStep = { if (it == RecoveryStep.SWITCH) loaded = env.texts.get("k") }),
                )
            env.caches.use {
                env.enterOutage()
                recover(env)
                assertFalse(env.caches.isInOutage())
                assertEquals("source-k", loaded, "the load ran before the switch")

                assertNull(env.l2.peek("app:texts:k"), "L2 does not hold the value of the outage")
                assertEquals(0L, env.entries, "the value of the outage was kept in memory in normal mode")
                if (mode == MarksMode.REMOTE) env.enterOutage()
                env.answer = { "newer" }
                assertEquals("newer", env.texts.get("k"), "the value of the outage was served")
            }
        }

    /**
     * The load checks the outage mode while the instance is down and is held inside the lock of its key, on a real thread,
     * until the recovery waits for that lock after the switch, or has ended without waiting.
     */
    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a store under way at the switch does not write after the memory is emptied again`(mode: MarksMode) =
        runTest {
            val inside = CountDownLatch(1)
            val proceed = CountDownLatch(1)
            val recovered = AtomicBoolean()
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val loads = LoadDispatcher(testDispatcher)
            lateinit var env: MarksEnv
            var reader: Thread? = null
            var releaser: Thread? = null
            var waited = false
            val checkpoints =
                Checkpoints(
                    insideStore = { key ->
                        // Not the load of another key, which makes the instance find the outage.
                        if (key == "k") {
                            inside.countDown()
                            proceed.await(SAFETY_SECONDS, TimeUnit.SECONDS)
                        }
                    },
                    beforeRecoveryStep = { step ->
                        if (step == RecoveryStep.SWITCH) {
                            loads.onThreads = true
                            reader = thread(isDaemon = true) { runBlocking { env.texts.get("k") } }
                            assertTrue(inside.await(SAFETY_SECONDS, TimeUnit.SECONDS), "the load reached the store")
                            loads.onThreads = false
                            releaser =
                                thread {
                                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SAFETY_SECONDS)
                                    while (!waited && !recovered.get() && System.nanoTime() < deadline) {
                                        waited = env.caches.hasThreadWaitingForMark("texts", "k")
                                        Thread.onSpinWait()
                                    }
                                    proceed.countDown()
                                }
                        }
                    },
                )
            env = envWithLoadsOn(loads, testDispatcher, mode, checkpoints)
            env.caches.use {
                try {
                    env.enterOutage()
                    recover(env)
                    recovered.set(true)
                    releaser?.join(SAFETY_SECONDS * 1_000)
                    reader?.join(SAFETY_SECONDS * 1_000)

                    assertFalse(env.caches.isInOutage())
                    assertEquals(0L, env.entries, "the store wrote after the memory was emptied")
                    assertTrue(waited, "the recovery did not wait for the store under way")
                } finally {
                    proceed.countDown()
                    reader?.join(SAFETY_SECONDS * 1_000)
                }
            }
        }

    /**
     * §3, one load per key and instance. A store of `k` held as above makes the recovery wait in the second emptying of the
     * memory, after the switch. A load of `d` starts meanwhile, in normal mode, and is still querying the source when that
     * emptying ends: a later `get` of `d` waits for it.
     */
    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a load started after the switch is not detached when the memory is emptied again`(mode: MarksMode) =
        runTest {
            val inside = CountDownLatch(1)
            val proceed = CountDownLatch(1)
            val querying = CountDownLatch(1)
            val answer = CompletableDeferred<Unit>()
            val recovered = AtomicBoolean()
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val loads = LoadDispatcher(testDispatcher)
            lateinit var env: MarksEnv
            var reader: Thread? = null
            var firstReader: Thread? = null
            var releaser: Thread? = null
            var first: Result<String?>? = null
            var waited = false
            var queried = false
            val checkpoints =
                Checkpoints(
                    insideStore = { key ->
                        if (key == "k") {
                            inside.countDown()
                            proceed.await(SAFETY_SECONDS, TimeUnit.SECONDS)
                        }
                    },
                    beforeRecoveryStep = { step ->
                        if (step == RecoveryStep.SWITCH) {
                            loads.onThreads = true
                            reader = thread(isDaemon = true) { runBlocking { env.texts.get("k") } }
                            assertTrue(inside.await(SAFETY_SECONDS, TimeUnit.SECONDS), "the load reached the store")
                            loads.onThreads = false
                            releaser =
                                thread(isDaemon = true) {
                                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SAFETY_SECONDS)
                                    while (!waited && !recovered.get() && System.nanoTime() < deadline) {
                                        waited = env.caches.hasThreadWaitingForMark("texts", "k")
                                        Thread.onSpinWait()
                                    }
                                    // The thread of the test is blocked in the recovery: only this one starts loads now.
                                    if (waited) {
                                        loads.onThreads = true
                                        firstReader =
                                            thread(isDaemon = true) {
                                                first = runCatching { runBlocking { env.texts.get("d") } }
                                            }
                                        queried = querying.await(SAFETY_SECONDS, TimeUnit.SECONDS)
                                        loads.onThreads = false
                                    }
                                    proceed.countDown()
                                }
                        }
                    },
                )
            env = envWithLoadsOn(loads, testDispatcher, mode, checkpoints)
            env.answer = { key ->
                if (key == "d") {
                    querying.countDown()
                    answer.await()
                }
                "source-$key"
            }
            env.caches.use {
                try {
                    env.enterOutage()
                    recover(env)
                    recovered.set(true)
                    releaser?.join(SAFETY_SECONDS * 1_000)
                    reader?.join(SAFETY_SECONDS * 1_000)
                    assertFalse(env.caches.isInOutage())
                    assertTrue(waited, "the recovery did not wait for the store under way")
                    assertTrue(queried, "the load of d was querying the source while the recovery waited")

                    val second = async { env.texts.get("d") }
                    runCurrent()
                    answer.complete(Unit)
                    runCurrent()
                    firstReader?.join(SAFETY_SECONDS * 1_000)

                    assertEquals("source-d", second.await())
                    assertEquals("source-d", first?.getOrThrow())
                    assertEquals(1, env.calls("d"), "two loads of the same key were under way")
                } finally {
                    proceed.countDown()
                    answer.complete(Unit)
                    runCurrent()
                    reader?.join(SAFETY_SECONDS * 1_000)
                    firstReader?.join(SAFETY_SECONDS * 1_000)
                }
            }
        }

    /** Guard: the recovery detaches the loads of the outage, so a later `get` does not wait for them. */
    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a get after the return to normal mode does not join a load begun during the outage`(mode: MarksMode) =
        runTest {
            val gate = Gate()
            val env = MarksEnv(this, mode)
            env.answer = { key ->
                if (key == "d" && env.calls("d") == 1) {
                    gate.pass()
                    "old"
                } else {
                    "newer"
                }
            }
            env.caches.use {
                try {
                    env.enterOutage()
                    val during = async { env.texts.get("d") }
                    gate.reached.await()
                    recover(env)
                    assertFalse(env.caches.isInOutage())

                    val after = async { env.texts.get("d") }
                    runCurrent()

                    assertTrue(after.isCompleted, "the get waits for the load of the outage")
                    assertEquals("newer", after.await(), "the get received the value of the load of the outage")
                    assertEquals(2, env.calls("d"), "the get did not start its own load")
                    gate.release.complete(Unit)
                    assertEquals("old", during.await(), "the caller of the outage still gets its value")
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    /** Guard: after the switch, the value of an undeleted key lives in memory for `outageTtl`. */
    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a key left undeleted and read after the switch keeps its value for outageTtl`(mode: MarksMode) =
        runTest {
            val env = MarksEnv(this, mode, memoryTtl = 10.seconds)
            env.caches.use {
                env.enterOutage()
                env.texts.invalidate("k")
                env.l2.recover()
                env.l2.failAll(L2Op.DELETE, InMemoryL2Store.rejected())
                advanceTimeBy(5.seconds)
                runCurrent()
                assertFalse(env.caches.isInOutage())

                assertEquals("source-k", env.texts.get("k"))
                advanceTimeBy(9.seconds)
                runCurrent()
                assertEquals("source-k", env.texts.get("k"))
                assertEquals(1, env.calls("k"), "served from memory within outageTtl")
                advanceTimeBy(2.seconds)
                runCurrent()
                env.texts.get("k")
                assertEquals(2, env.calls("k"), "outageTtl passed")
            }
        }

    /** Guard: a key left undeleted by the recovery is not read from L2, so its value is kept in memory. */
    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a load of a key that the recovery left undeleted still keeps its value`(mode: MarksMode) =
        runTest {
            val held = Held(this, mode, RecoveryStep.SWITCH)
            val env = held.env
            env.caches.use {
                try {
                    env.enterOutage()
                    env.texts.invalidate("k")
                    env.l2.recover()
                    env.l2.failAll(L2Op.DELETE, InMemoryL2Store.rejected())
                    advanceTimeBy(5.seconds)
                    runCurrent()
                    assertFalse(env.caches.isInOutage())

                    held.gate.release.complete(Unit)
                    held.loading.await().getOrThrow()

                    assertEquals(1L, env.entries, "the value of an undeleted key is kept in memory")
                    assertEquals("source-k", env.texts.get("k"))
                    assertEquals(1, env.calls("k"), "no new query of the source")
                } finally {
                    held.gate.release.complete(Unit)
                }
            }
        }

    /** Guard: being undeleted does not replace the check of the mark. */
    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a change refused after the recovery still discards the load under way`(mode: MarksMode) =
        runTest {
            val held = Held(this, mode, RecoveryStep.SWITCH)
            val env = held.env
            env.caches.use {
                try {
                    env.enterOutage()
                    recover(env)
                    env.l2.failAll(L2Op.DELETE, InMemoryL2Store.rejected())
                    assertThrowsSuspend<SmartCacheException> { env.texts.invalidate("k") }
                    assertFalse(env.caches.isInOutage())

                    held.gate.release.complete(Unit)
                    held.loading.await().getOrThrow()

                    assertEquals(0L, env.entries, "the load that the change discarded stored its value")
                } finally {
                    held.gate.release.complete(Unit)
                }
            }
        }

    /** Guard: a load that stores while the instance is still down keeps its value. */
    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a load that stores while the instance is down keeps its value`(mode: MarksMode) =
        runTest {
            val env = MarksEnv(this, mode)
            env.caches.use {
                env.enterOutage()
                env.texts.get("k")

                assertEquals("source-k", env.texts.get("k"))
                assertEquals(1, env.calls("k"))
                assertTrue(env.caches.isInOutage())
            }
        }
}
