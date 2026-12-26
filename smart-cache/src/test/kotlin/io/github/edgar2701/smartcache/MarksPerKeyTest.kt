// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.ValueCodec
import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.reflect.KType
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal enum class MarksMode { LOCAL, REMOTE, TIERED }

/** A change of a key by this instance, or the notice of one made by another instance. */
internal enum class OtherChange { INVALIDATE, WRITE, PUT, NOTICE }

/** `Marks` once had 256 shared counters: these two `String` keys fell in the same one. */
private const val LOADED = "b42"
private const val OTHER = "a"

/**
 * One cache `texts` of `String` keys in [mode], with its doubles. The source records every key it is asked for and
 * answers with [answer]. `remote` has `outageTtl`, so that it has memory, unless [remoteMemory] is off.
 * [memoryTtl], when given, is the `outageTtl` of the cache.
 */
internal class MarksEnv(
    scope: TestScope,
    val mode: MarksMode,
    checkpoints: Checkpoints = Checkpoints.NONE,
    remoteMemory: Boolean = true,
    codecFactory: (KType) -> ValueCodec<*> = { valueCodecFor<Any>(it) },
    val l2: InMemoryL2Store = InMemoryL2Store(),
    val hub: InMemoryBusHub = InMemoryBusHub(),
    build: (TestScope.() -> SmartCaches)? = null,
    memoryTtl: Duration? = null,
) {
    private val sourceCalls = CopyOnWriteArrayList<String>()
    var answer: suspend (String) -> String? = { "source-$it" }

    val caches: SmartCaches =
        build?.invoke(scope) ?: when (mode) {
            MarksMode.LOCAL -> scope.localCaches(checkpoints)
            MarksMode.REMOTE -> scope.remoteCaches(l2, checkpoints = checkpoints, codecFactory = codecFactory)
            MarksMode.TIERED -> scope.tieredCaches(l2, hub.bus(), checkpoints = checkpoints, codecFactory = codecFactory)
        }
    val texts: SmartCache<String, String> =
        caches.cache<String, String>(
            "texts",
            source = { key ->
                sourceCalls += key
                answer(key)
            },
        ) {
            ttl = 10.minutes
            loadTimeout = 10.seconds
            if (mode == MarksMode.REMOTE && remoteMemory) outageTtl = 1.minutes
            if (memoryTtl != null) outageTtl = memoryTtl
        }

    fun calls(key: String): Int = sourceCalls.count { it == key }

    val openMarks: Int get() = caches.openMarks("texts")

    /** Valkey stops answering and a load of another key finds it out. */
    suspend fun enterOutage() {
        l2.goDown()
        texts.get("x")
        assertTrue(caches.isInOutage())
    }
}

/** Stops the first coroutine that reaches a checkpoint for [key]; the later ones go through. */
private class FirstPass(
    private val key: String,
) {
    val gate = Gate()
    private val taken = AtomicBoolean()

    suspend fun pass(reachedKey: String) {
        if (reachedKey == key && taken.compareAndSet(false, true)) gate.pass()
    }

    fun release() {
        gate.release.complete(Unit)
    }
}

/** §3: a mark belongs to one key, so only a change of that key discards a load or a `put` under way. */
class MarksPerKeyTest {
    private suspend fun MarksEnv.change(change: OtherChange) {
        when (change) {
            OtherChange.INVALIDATE -> texts.invalidate(OTHER)
            OtherChange.WRITE -> texts.write(OTHER) {}
            OtherChange.PUT -> texts.put(OTHER, "put")
            OtherChange.NOTICE -> hub.inject("app:inv", "other-instance\ntexts\n$OTHER")
        }
    }

    /** The load of [LOADED] left its value where [MarksEnv.mode] keeps it, and it is served without the source. */
    private suspend fun MarksEnv.assertLoadWasStored() {
        if (mode != MarksMode.LOCAL) assertNotNull(l2.peek("app:texts:$LOADED"), "L2 does not hold the value: ${l2.events}")
        val gets = l2.gets
        assertEquals("source-$LOADED", texts.get(LOADED))
        assertEquals(1, calls(LOADED), "the source of $LOADED was queried again: the load stored nothing")
        if (mode == MarksMode.TIERED) assertEquals(gets, l2.gets, "L1 does not hold the value")
    }

    @ParameterizedTest
    @CsvSource(
        "LOCAL, INVALIDATE",
        "LOCAL, WRITE",
        "LOCAL, PUT",
        "REMOTE, INVALIDATE",
        "REMOTE, WRITE",
        "REMOTE, PUT",
        "TIERED, INVALIDATE",
        "TIERED, WRITE",
        "TIERED, PUT",
        "TIERED, NOTICE",
    )
    internal fun `a change of another key does not discard the load under way`(
        mode: MarksMode,
        change: OtherChange,
    ) = runTest {
        val gate = Gate()
        val env = MarksEnv(this, mode, Checkpoints(afterSource = { if (it == LOADED) gate.pass() }))
        env.caches.use {
            val loading = async { env.texts.get(LOADED) }
            gate.reached.await()
            env.change(change)
            gate.release.complete(Unit)

            assertEquals("source-$LOADED", loading.await())
            env.assertLoadWasStored()
        }
    }

    @ParameterizedTest
    @EnumSource(MarksMode::class)
    internal fun `a load of another key that expires by loadTimeout does not discard the load under way`(mode: MarksMode) =
        runTest {
            val gate = Gate()
            val never = CompletableDeferred<Unit>()
            val env = MarksEnv(this, mode, Checkpoints(afterSource = { if (it == LOADED) gate.pass() }))
            env.answer = { key ->
                if (key == OTHER) never.await()
                "source-$key"
            }
            env.caches.use {
                val loading = async { env.texts.get(LOADED) }
                gate.reached.await()
                val expiring = async { runCatching { env.texts.get(OTHER) } }
                advanceTimeBy(11.seconds)
                runCurrent()
                assertTrue(expiring.await().exceptionOrNull() is LoadTimeoutException, "the load of $OTHER expired")
                gate.release.complete(Unit)

                assertEquals("source-$LOADED", loading.await())
                env.assertLoadWasStored()
            }
        }

    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `during an outage an invalidate of another key does not discard the load under way`(mode: MarksMode) =
        runTest {
            val gate = Gate()
            val env = MarksEnv(this, mode, Checkpoints(afterSource = { if (it == LOADED) gate.pass() }))
            env.caches.use {
                env.enterOutage()
                val loading = async { env.texts.get(LOADED) }
                gate.reached.await()
                env.texts.invalidate(OTHER)
                gate.release.complete(Unit)
                loading.await()

                assertEquals("source-$LOADED", env.texts.get(LOADED))
                assertEquals(1, env.calls(LOADED), "the value of $LOADED was not kept in memory")
            }
        }

    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a put whose SET gets no answer keeps its value although another key was invalidated meanwhile`(mode: MarksMode) =
        runTest {
            val gate = Gate()
            val env = MarksEnv(this, mode)
            env.l2.hook = { op, key -> if (op == L2Op.SET && key == "app:texts:$LOADED") gate.pass() }
            env.l2.failAll(L2Op.SET)
            env.l2.failAll(L2Op.PROBE)
            env.caches.use {
                try {
                    val putting = async { env.texts.put(LOADED, "put") }
                    gate.reached.await()
                    env.texts.invalidate(OTHER)
                    gate.release.complete(Unit)
                    putting.await()

                    assertTrue(env.caches.isInOutage())
                    assertEquals("put", env.texts.get(LOADED), "the value of the put was not kept in memory")
                    assertEquals(0, env.calls(LOADED))
                } finally {
                    gate.release.complete(Unit)
                }
            }
        }

    /** Where the `put` is stopped when the load of its key starts. */
    internal enum class PutHeld {
        /** In outage mode, after its first `drop` and before noting the key. */
        BEFORE_NOTE_PENDING,

        /** In outage mode, after noting the key and before storing in memory. */
        BEFORE_LOCAL_STORE,

        /** In normal mode, with its SET unanswered, before storing in memory. */
        BEFORE_LOCAL_STORE_AFTER_UNANSWERED_SET,
    }

    private fun checkpointsFor(
        held: PutHeld,
        atPut: FirstPass,
        atLoad: FirstPass? = null,
    ) = Checkpoints(
        beforeNotePending = { if (held == PutHeld.BEFORE_NOTE_PENDING) atPut.pass(it) },
        beforeLocalStore = { if (held != PutHeld.BEFORE_NOTE_PENDING) atPut.pass(it) },
        afterSource = { atLoad?.pass(it) },
    )

    private suspend fun MarksEnv.prepare(held: PutHeld) {
        answer = { "old" }
        if (held == PutHeld.BEFORE_LOCAL_STORE_AFTER_UNANSWERED_SET) {
            l2.failAll(L2Op.SET)
            l2.failAll(L2Op.PROBE)
        } else {
            enterOutage()
        }
    }

    @ParameterizedTest
    @CsvSource(
        "TIERED, BEFORE_NOTE_PENDING",
        "REMOTE, BEFORE_NOTE_PENDING",
        "TIERED, BEFORE_LOCAL_STORE",
        "REMOTE, BEFORE_LOCAL_STORE",
        "TIERED, BEFORE_LOCAL_STORE_AFTER_UNANSWERED_SET",
        "REMOTE, BEFORE_LOCAL_STORE_AFTER_UNANSWERED_SET",
    )
    internal fun `a load that starts while a put is under way does not replace the value of the put in memory`(
        mode: MarksMode,
        held: PutHeld,
    ) = runTest {
        val atPut = FirstPass("k")
        val atLoad = FirstPass("k")
        val env = MarksEnv(this, mode, checkpointsFor(held, atPut, atLoad))
        env.caches.use {
            try {
                env.prepare(held)
                val putting = async { env.texts.put("k", "put") }
                atPut.gate.reached.await()
                val loading = async { env.texts.get("k") }
                atLoad.gate.reached.await()
                atPut.release()
                putting.await()
                atLoad.release()
                loading.await()

                assertEquals("put", env.texts.get("k"), "the load replaced the value of the put")
                assertEquals(1, env.calls("k"), "no new query of the source")
            } finally {
                atPut.release()
                atLoad.release()
            }
        }
    }

    @ParameterizedTest
    @CsvSource(
        "TIERED, BEFORE_NOTE_PENDING",
        "REMOTE, BEFORE_NOTE_PENDING",
        "TIERED, BEFORE_LOCAL_STORE",
        "REMOTE, BEFORE_LOCAL_STORE",
        "TIERED, BEFORE_LOCAL_STORE_AFTER_UNANSWERED_SET",
        "REMOTE, BEFORE_LOCAL_STORE_AFTER_UNANSWERED_SET",
    )
    internal fun `an invalidate of the same key while a put is under way leaves the value of the put out of memory`(
        mode: MarksMode,
        held: PutHeld,
    ) = runTest {
        val atPut = FirstPass("k")
        val env = MarksEnv(this, mode, checkpointsFor(held, atPut))
        env.caches.use {
            try {
                env.prepare(held)
                val putting = async { env.texts.put("k", "put") }
                atPut.gate.reached.await()
                env.texts.invalidate("k")
                atPut.release()
                putting.await()

                assertEquals("old", env.texts.get("k"), "the value of the put stayed in memory")
                assertEquals(1, env.calls("k"))
            } finally {
                atPut.release()
            }
        }
    }

    @ParameterizedTest
    @CsvSource("TIERED", "REMOTE")
    internal fun `a get after the value of a put left memory does not join a load that started before the put stored`(mode: MarksMode) =
        runTest {
            val atPut = FirstPass("k")
            val atLoad = FirstPass("k")
            val checkpoints = checkpointsFor(PutHeld.BEFORE_LOCAL_STORE, atPut, atLoad)
            // Shorter than loadTimeout: the value leaves memory while the first load is still under way.
            val env = MarksEnv(this, mode, checkpoints, memoryTtl = 5.seconds)
            env.caches.use {
                try {
                    env.enterOutage()
                    env.answer = { if (env.calls("k") == 1) "old" else "new" }
                    val putting = async { env.texts.put("k", "put") }
                    atPut.gate.reached.await()
                    val loading = async { env.texts.get("k") }
                    atLoad.gate.reached.await()
                    atPut.release()
                    putting.await()
                    assertEquals("put", env.texts.get("k"))
                    advanceTimeBy(6.seconds)

                    val later = async { env.texts.get("k") }
                    runCurrent()

                    assertEquals(2, env.calls("k"), "the get joined the load that started before the put stored")
                    assertEquals("new", later.await())
                    atLoad.release()
                    assertEquals("old", loading.await())
                } finally {
                    atPut.release()
                    atLoad.release()
                }
            }
        }
}
