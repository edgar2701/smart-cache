// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

/**
 * [callers] that repeat [operation], each as soon as its last one ends, during [Parameters.WARM_UP] and then
 * [Parameters.MEASURED]; returns the throughput and the latencies of the second part. [betweenThem] runs in between.
 */
internal suspend fun closedLoop(
    callers: Int,
    betweenThem: () -> Unit = {},
    operation: suspend () -> Unit,
): List<Figure> {
    repeatFor(Parameters.WARM_UP, callers, operation)
    betweenThem()
    val measured = repeatFor(Parameters.MEASURED, callers, operation)
    val sorted = Latencies.merged(measured.callers)
    return listOf(
        Figure("per second", measured.operations / (measured.nanos / 1e9), Format.RATE),
        time("p50", percentile(sorted, 50.0)),
        time("p99", percentile(sorted, 99.0)),
    )
}

private class Loop(
    val operations: Long,
    val nanos: Long,
    val callers: List<Latencies>,
)

// A read from memory never suspends: without a yield now and then, only as many callers as threads would ever run.
private const val OPERATIONS_PER_YIELD = 64

private suspend fun repeatFor(
    duration: Duration,
    callers: Int,
    operation: suspend () -> Unit,
): Loop {
    val latencies = List(callers) { Latencies() }
    val operations = AtomicLong()
    val start = System.nanoTime()
    val end = start + duration.inWholeNanoseconds
    coroutineScope {
        for (own in latencies) {
            launch(Dispatchers.Default) {
                var before = System.nanoTime()
                while (before < end) {
                    operation()
                    own.add(System.nanoTime() - before)
                    if (own.count % OPERATIONS_PER_YIELD == 0L) yield()
                    before = System.nanoTime()
                }
                operations.addAndGet(own.count)
            }
        }
    }
    return Loop(operations.get(), System.nanoTime() - start, latencies)
}
