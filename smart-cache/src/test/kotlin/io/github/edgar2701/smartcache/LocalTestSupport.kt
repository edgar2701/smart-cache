// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/**
 * A `local` [SmartCaches] whose clock, load dispatcher and Caffeine executor all come from the scheduler of
 * `runTest`: time is virtual and eviction runs inline.
 */
internal fun TestScope.localCaches(checkpoints: Checkpoints = Checkpoints.NONE): SmartCaches =
    StandardTestDispatcher(testScheduler).let { testDispatcher ->
        SmartCaches(
            CacheRuntime(
                ticker = Ticker { testScheduler.currentTime * 1_000_000L },
                dispatcher = testDispatcher,
                executor = Executor { it.run() },
                checkpoints = checkpoints,
                timerDispatcher = testDispatcher,
            ),
        )
    }

/** Stops a load at a checkpoint: [reached] says it is there, [release] lets it continue. */
internal class Gate {
    val reached = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()

    suspend fun pass() {
        reached.complete(Unit)
        release.await()
    }
}

/** A source of truth that counts its calls and answers with [answer]. */
internal class CountingSource(
    private val answer: suspend (Long) -> UserDto? = { UserDto(it.toString(), "name-$it") },
) {
    private val counter = AtomicInteger()
    val calls: Int get() = counter.get()

    suspend operator fun invoke(key: Long): UserDto? {
        counter.incrementAndGet()
        return answer(key)
    }
}
