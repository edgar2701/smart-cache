// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import kotlin.math.ceil

/** Nearest-rank percentile of [sorted] (ascending): the smallest value with at least [percent] % of values up to it. */
internal fun percentile(
    sorted: LongArray,
    percent: Double,
): Long {
    require(sorted.isNotEmpty()) { "no values" }
    require(percent > 0.0 && percent <= 100.0) { "percent must be in (0, 100]" }
    // Multiplying before dividing keeps exact ranks exact: 7 % of 100 is rank 7, not 8.
    val rank = ceil(percent * sorted.size / 100.0 - RANK_TOLERANCE).toInt()
    return sorted[rank.coerceIn(1, sorted.size) - 1]
}

private const val RANK_TOLERANCE = 1e-9

/** The median and the range of the runs of a figure. */
internal data class Summary(
    val median: Double,
    val lowest: Double,
    val highest: Double,
)

/** With an even number of [runs], the median is the mean of the two middle ones. */
internal fun summarize(runs: List<Double>): Summary {
    require(runs.isNotEmpty()) { "no runs" }
    val sorted = runs.sorted()
    val middle = sorted.size / 2
    val median = if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
    return Summary(median, sorted.first(), sorted.last())
}
