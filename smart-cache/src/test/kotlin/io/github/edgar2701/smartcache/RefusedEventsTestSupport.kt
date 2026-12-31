// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.InvalidationBus
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.OutageLimits
import io.github.edgar2701.smartcache.internal.RecoveryStep
import io.github.edgar2701.smartcache.internal.ValueCodec
import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import kotlin.reflect.KType
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The reason of [InMemoryL2Store.rejected], the class name of most refusals. */
internal const val REFUSAL = "RequestException"

/** The data of one `RefusedChangesEvent`, to compare. */
internal data class Changes(
    val cacheName: String = "users",
    val refused: Long = 0,
    val deleted: Long = 0,
    val expired: Long = 0,
    val untracked: Long = 0,
    val waiting: Int = 0,
    val reason: String? = null,
) {
    constructor(event: RefusedChangesEvent) : this(
        event.cacheName,
        event.refused,
        event.deleted,
        event.expired,
        event.untracked,
        event.waiting,
        event.reason,
    )
}

/**
 * What holds over all the events of one instance: per cache, every refused key is closed at most once, and
 * `refused` = closed ones + `waiting`.
 *
 * `untracked` also counts changes that close no reported key (never refused, or of a key that stays reported), which the
 * events do not tell apart: [neverRefused] says how many there are in each cache. Without any, the equation is checked after every event too.
 */
internal fun assertBalanced(
    events: List<Changes>,
    neverRefused: Map<String, Long> = emptyMap(),
) {
    for ((cache, ofCache) in events.groupBy { it.cacheName }) {
        val never = neverRefused[cache] ?: 0L
        var open = 0L
        for (event in ofCache) {
            assertTrue(
                listOf(event.refused, event.deleted, event.expired, event.untracked).any { it != 0L },
                "an event with nothing to count: $event",
            )
            assertTrue(
                listOf(event.refused, event.deleted, event.expired, event.untracked).all { it >= 0 } && event.waiting >= 0,
                "a negative count: $event",
            )
            open += event.refused - event.deleted - event.expired - event.untracked
            if (never == 0L) assertEquals(open, event.waiting.toLong(), "waiting of $cache after $event, of $ofCache")
        }
        assertEquals(open + never, ofCache.last().waiting.toLong(), "refused = closed + waiting in $cache: $ofCache")
    }
}

/** The sum of the counts of [events], with the `waiting` and `reason` of the last one. */
internal fun total(events: List<Changes>): Changes =
    Changes(
        events.map { it.cacheName }.distinct().single(),
        events.sumOf { it.refused },
        events.sumOf { it.deleted },
        events.sumOf { it.expired },
        events.sumOf { it.untracked },
        events.last().waiting,
        events.last().reason,
    )

/**
 * One instance in [mode] over the doubles of [RefusedEnv], with [listener] on the virtual time of the test.
 * [duringRecovery] runs once, in the step [at] of the first recovery.
 */
internal class EventsScene(
    private val test: TestScope,
    val mode: RefusedMode,
    val listener: RecordingListener = RecordingListener(),
    at: RecoveryStep = RecoveryStep.BUMP_MARKS,
    wrapStore: (InMemoryL2Store) -> L2Store = { it },
    wrapBus: (InvalidationBus) -> InvalidationBus = { it },
    codecFactory: (KType) -> ValueCodec<*> = { valueCodecFor<Any>(it) },
    life: Duration = 10.minutes,
    realEvents: Boolean = false,
    listenerWait: Duration = Duration.ZERO,
    closeWait: Duration = 5.seconds,
    withListener: Boolean = true,
    eventDispatcher: CoroutineDispatcher? = null,
) : AutoCloseable {
    val env = RefusedEnv()
    var duringRecovery: suspend () -> Unit = {}
    private var ran = false

    val runtime: CacheRuntime =
        test.testRuntime(
            checkpoints =
                Checkpoints(
                    beforeRecoveryStep = { step ->
                        if (step == at && !ran) {
                            ran = true
                            duringRecovery()
                        }
                    },
                ),
            logger = env.logger,
            listener = listener.takeIf { withListener },
            realEvents = realEvents,
            listenerWait = listenerWait,
            closeWait = closeWait,
            eventDispatcher = eventDispatcher,
        )

    val caches: SmartCaches =
        if (mode == RefusedMode.TIERED) {
            test.tieredCaches(wrapStore(env.l2), wrapBus(env.hub.bus()), codecFactory = codecFactory, runtime = runtime)
        } else {
            test.remoteCaches(wrapStore(env.l2), codecFactory = codecFactory, runtime = runtime)
        }

    val users: SmartCache<Long, UserDto> = caches.users(env, mode, life)

    val events: List<Changes> get() = listener.changes.toList()

    fun cache(name: String): SmartCache<Long, UserDto> = caches.users(env, mode, name = name)

    /** An `invalidate` that Valkey refuses, or that has no answer to give its caller. */
    suspend fun invalidate(
        key: Long,
        cache: SmartCache<Long, UserDto> = users,
    ) {
        runCatching { cache.invalidate(key) }
    }

    suspend fun put(key: Long) {
        runCatching { users.put(key, UserDto("$key", "put")) }
    }

    /** Valkey stops answering reads and probes, and a `get` of a key that nothing holds finds out. */
    suspend fun goDown(key: Long = 999) {
        env.l2.failAll(L2Op.GET)
        env.l2.failAll(L2Op.PROBE)
        users.get(key)
        test.runCurrent()
        assertTrue(caches.isInOutage(), "the instance is down")
    }

    /** Valkey answers again and the probe runs, with the recovery. */
    fun comeBack() {
        env.l2.recover()
        test.step(5.seconds)
    }

    /** What the listener got since the last call of [newEvents], after whatever was due now ran. */
    fun newEvents(): List<Changes> {
        test.runCurrent()
        return events.drop(seen).also { seen += it.size }
    }

    private var seen = 0

    override fun close() {
        caches.close()
    }
}

/** As many keys as the limit, plus [extra], none of them one of the keys of a test. */
internal suspend fun EventsScene.fill(extra: Int = 0) {
    for (key in FILLER until FILLER + OutageLimits.PENDING_LIMIT + extra) invalidate(key)
}

/** Key 1 refused in normal mode and reported, then an outage: pending. */
internal suspend fun EventsScene.refusedAndDown(test: TestScope) {
    env.refusals = 1
    invalidate(1)
    test.step(1.seconds)
    goDown()
    assertEquals(listOf(Changes(refused = 1, waiting = 1, reason = REFUSAL)), newEvents())
}

/**
 * [inner] that refuses the `DEL` of the keys from [FILLER] on while [refusing], and keeps no record of them: for the
 * tests with more keys than the limit, where the record of [InMemoryL2Store] would cost quadratic time.
 */
internal class FillerStore(
    private val inner: InMemoryL2Store,
) : L2Store by inner {
    var refusing = true

    override suspend fun delete(key: String) {
        if (key.substringAfterLast(':').toLong() < FILLER) {
            inner.delete(key)
        } else if (refusing) {
            throw InMemoryL2Store.rejected()
        }
    }
}

/** A bus that publishes no notice of the keys from [FILLER] on, as [FillerStore]. */
internal class FillerBus(
    private val inner: InvalidationBus,
) : InvalidationBus by inner {
    override suspend fun publish(message: String) {
        if (message.substringAfterLast('\n').toLong() < FILLER) inner.publish(message)
    }
}

/**
 * A bus for the tests with [FillerStore] that can stop one notice: the next one that is not of a filler key waits at
 * [gate], if any, and then every one fails with [failure] while it is set.
 */
internal class NoticeBus(
    private val inner: InvalidationBus,
) : InvalidationBus by inner {
    var gate: Gate? = null
    var failure: Exception? = null

    override suspend fun publish(message: String) {
        if (message.substringAfterLast('\n').toLong() >= FILLER) return
        val held = gate
        gate = null
        held?.pass()
        failure?.let { throw it }
        inner.publish(message)
    }
}

/** The first of the keys that only fill the limit. */
internal const val FILLER = 1_000L
