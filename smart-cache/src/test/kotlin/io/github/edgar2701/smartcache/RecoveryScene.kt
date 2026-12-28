// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.InvalidationBus
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.RecoveryStep
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * One instance in [mode] over the doubles of [RefusedEnv], for the tests of the recovery of §3.2. [duringRecovery] runs
 * once, in the step [at] of the first recovery: a key it changes is a leftover key.
 */
internal class RecoveryScene(
    private val test: TestScope,
    val mode: RefusedMode,
    private val at: RecoveryStep = RecoveryStep.BUMP_MARKS,
    wrapStore: (InMemoryL2Store) -> L2Store = { it },
    wrapBus: (InvalidationBus) -> InvalidationBus = { it },
) {
    val env = RefusedEnv()
    var duringRecovery: suspend () -> Unit = {}
    private var ran = false
    private val dispatcher = StandardTestDispatcher(test.testScheduler)

    private val checkpoints =
        Checkpoints(
            beforeRecoveryStep = { step ->
                env.l2.events += "STEP $step"
                if (step == at && !ran) {
                    ran = true
                    duringRecovery()
                }
            },
        )

    val caches: SmartCaches =
        if (mode == RefusedMode.TIERED) {
            test.tieredCaches(wrapStore(env.l2), wrapBus(env.hub.bus()), checkpoints = checkpoints, logger = env.logger)
        } else {
            test.remoteCaches(wrapStore(env.l2), checkpoints = checkpoints, logger = env.logger)
        }

    val users: SmartCache<Long, UserDto> = caches.users(env, mode)

    /** Virtual time, also from the unconfined coroutine that runs an order, where a plain `delay` would be real. */
    suspend fun spend(duration: Duration) = withContext(dispatcher) { delay(duration) }

    /** L2 holds the old value of every key of [keys], then Valkey goes down and [pending] are invalidated. */
    suspend fun outage(
        pending: List<Long>,
        others: List<Long> = emptyList(),
    ) {
        (pending + others).forEach { users.get(it) }
        env.version = "new"
        env.l2.goDown()
        pending.forEach { users.invalidate(it) }
    }

    /** Valkey answers again and the probe runs, with the recovery. */
    fun recover() {
        env.l2.recover()
        test.step(5.seconds)
    }

    /** The keys of the notices published. */
    fun announced(): List<Long> =
        env.hub.published.map {
            it.second
                .substringAfterLast('\n')
                .toLong()
        }

    fun inL2(key: Long): String? = env.l2.peek(l2Key(key))?.let { String(it) }

    fun events(from: Int): List<String> = env.l2.events.drop(from)

    companion object {
        fun l2Key(key: Long) = "app:users:$key"

        fun idOf(l2Key: String) = l2Key.substringAfterLast(':').toLong()
    }
}
