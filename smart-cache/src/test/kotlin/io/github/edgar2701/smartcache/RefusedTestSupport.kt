// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The three ways of §3.2 to behave for a key whose deletion or `put` Valkey refused. */
internal enum class RefusedMode { TIERED, REMOTE, REMOTE_WITH_OUTAGE_TTL }

/** The doubles of the tests of the refused deletions and writes (§3.2). */
internal class RefusedEnv {
    val l2 = InMemoryL2Store()
    val hub = InMemoryBusHub(l2.events)
    val logger = CapturingLogger()

    /** The value the source of truth has now. */
    var version = "old"

    /** How many more `DEL`s Valkey refuses; `Int.MAX_VALUE` is all of them. */
    var refusals = 0

    /** How many more `SET`s Valkey refuses, those of a load included. */
    var setRefusals = 0

    val source = CountingSource { UserDto(it.toString(), version) }

    init {
        l2.hook = { op, _ -> refuse(op) }
    }

    /** Throws the refusal of [op] if one is left. A test that replaces the hook of [l2] calls this after its own. */
    fun refuse(op: L2Op) {
        if (op == L2Op.DELETE && refusals > 0) {
            if (refusals != Int.MAX_VALUE) refusals--
            throw InMemoryL2Store.rejected()
        }
        if (op == L2Op.SET && setRefusals > 0) {
            if (setRefusals != Int.MAX_VALUE) setRefusals--
            throw InMemoryL2Store.rejected()
        }
    }

    fun dels(key: Long): Int = l2.events.count { it == "DEL app:users:$key" }

    fun warnings(from: Int = 0): List<String> = logger.messages.drop(from).filter { it.startsWith("WARNING") }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.step(duration: Duration) {
    advanceTimeBy(duration)
    runCurrent()
}

internal fun TestScope.open(
    env: RefusedEnv,
    mode: RefusedMode = RefusedMode.TIERED,
    checkpoints: Checkpoints = Checkpoints.NONE,
): SmartCaches =
    if (mode == RefusedMode.TIERED) {
        tieredCaches(env.l2, env.hub.bus(), checkpoints = checkpoints, logger = env.logger)
    } else {
        remoteCaches(env.l2, checkpoints = checkpoints, logger = env.logger)
    }

internal fun SmartCaches.users(
    env: RefusedEnv,
    mode: RefusedMode = RefusedMode.TIERED,
    life: Duration = 10.minutes,
    name: String = "users",
): SmartCache<Long, UserDto> =
    cache(name, source = env.source::invoke) {
        ttl = life
        if (mode == RefusedMode.TIERED) localTtl = minOf(life, 5.minutes)
        if (mode != RefusedMode.REMOTE) outageTtl = minOf(life, 10.seconds)
    }
