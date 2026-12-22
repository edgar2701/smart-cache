// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import com.github.benmanes.caffeine.cache.Ticker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.Executor

/**
 * What a [io.github.edgar2701.smartcache.SmartCaches] needs from its surroundings. Tests replace all of it:
 * the [ticker] and the [dispatcher] come from `runTest`'s scheduler, the [executor] of Caffeine runs inline so that
 * eviction is observable, and [checkpoints] let a test stop a load at each step of the algorithm.
 */
internal class CacheRuntime(
    val ticker: Ticker = Ticker.systemTicker(),
    val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    val executor: Executor =
        java.util.concurrent.ForkJoinPool
            .commonPool(),
    val checkpoints: Checkpoints = Checkpoints.NONE,
)

/** Test hooks at the steps of `get` and `invalidate`. All of them do nothing by default. */
internal class Checkpoints(
    /** In the load, right after reading the mark. */
    val afterMark: suspend (key: String) -> Unit = {},
    /** In the load, right after the source returned a value. */
    val afterSource: suspend (key: String) -> Unit = {},
    /** In `guardarEnL1`, after the first mark check and before storing. */
    val beforeStore: suspend (key: String) -> Unit = {},
    /** In `guardarEnL1`, after storing and before the second mark check. */
    val afterStore: suspend (key: String) -> Unit = {},
    /**
     * In `guardarEnL1`, inside the lock of the mark, after the check and before the store. Not `suspend`: nothing may
     * suspend while the lock is held. A test blocks here with a latch to hold the lock from a real thread.
     */
    val insideStore: (key: String) -> Unit = {},
    /** In `invalidate`, before `drop`. A test can make it throw to simulate a failing invalidation. */
    val beforeInvalidate: suspend (key: String) -> Unit = {},
) {
    companion object {
        val NONE = Checkpoints()
    }
}
