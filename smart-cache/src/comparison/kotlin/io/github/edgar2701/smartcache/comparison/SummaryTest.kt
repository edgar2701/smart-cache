// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SummaryTest {
    private fun assertSummary(
        median: Double,
        lowest: Double,
        highest: Double,
        runs: List<Double>,
    ) {
        val summary = summarize(runs)

        assertEquals(median, summary.median, 1e-9, "median of $runs")
        assertEquals(lowest, summary.lowest, 1e-9, "lowest of $runs")
        assertEquals(highest, summary.highest, 1e-9, "highest of $runs")
    }

    @Test
    fun `one run is its own median, lowest and highest`() {
        assertSummary(5.0, 5.0, 5.0, listOf(5.0))
    }

    @Test
    fun `the median of an odd number of runs is the middle one, in any order`() {
        assertSummary(2.0, 1.0, 30.0, listOf(30.0, 1.0, 2.0))
    }

    @Test
    fun `the median of an even number of runs is the mean of the two middle ones`() {
        assertSummary(2.5, 1.0, 10.0, listOf(10.0, 1.0, 3.0, 2.0))
    }

    @Test
    fun `equal runs give that value three times`() {
        assertSummary(4.0, 4.0, 4.0, listOf(4.0, 4.0, 4.0))
    }

    @Test
    fun `no runs are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { summarize(emptyList()) }
    }
}
