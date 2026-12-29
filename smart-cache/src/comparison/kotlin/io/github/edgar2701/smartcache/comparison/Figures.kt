// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

/** How a figure is written. [TIME] is in nanoseconds. [RATIO] has two decimals. [SINCE] is a [TIME] that can also be [NEVER] or [ONGOING]. */
internal enum class Format {
    COUNT,
    RATE,
    PERCENT,
    RATIO,
    TIME,
    SINCE,
}

internal const val NEVER = Double.NEGATIVE_INFINITY
internal const val ONGOING = Double.POSITIVE_INFINITY

/** One measured number of a subject in a run. */
internal data class Figure(
    val name: String,
    val value: Double,
    val format: Format,
)

/** The figures of a subject in one run, for one [case] of a scenario (empty if the scenario has a single one). */
internal data class Measured(
    val case: String,
    val figures: List<Figure>,
)

internal fun count(
    name: String,
    value: Long,
) = Figure(name, value.toDouble(), Format.COUNT)

internal fun time(
    name: String,
    nanos: Long,
) = Figure(name, nanos.toDouble(), Format.TIME)
