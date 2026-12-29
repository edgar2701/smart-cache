// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Nearest rank: the smallest value with at least `percent` % of the values less than or equal to it. */
class PercentileTest {
    private val hundred = LongArray(100) { it + 1L }

    @Test
    fun `every percentile of a single value is that value`() {
        val one = longArrayOf(7)

        for (percent in listOf(0.001, 1.0, 50.0, 99.0, 100.0)) assertEquals(7L, percentile(one, percent), "p$percent")
    }

    @Test
    fun `the percentiles of a hundred values are the values at those ranks`() {
        assertEquals(1L, percentile(hundred, 1.0))
        assertEquals(50L, percentile(hundred, 50.0))
        assertEquals(99L, percentile(hundred, 99.0))
        assertEquals(100L, percentile(hundred, 100.0))
    }

    @Test
    fun `a percentile that falls exactly on a rank does not move to the next one`() {
        assertEquals(7L, percentile(hundred, 7.0))
    }

    @Test
    fun `a percentile between two ranks takes the higher one`() {
        assertEquals(51L, percentile(hundred, 50.5))
        val three = longArrayOf(10, 20, 30)
        assertEquals(10L, percentile(three, 33.0))
        assertEquals(20L, percentile(three, 34.0))
        assertEquals(20L, percentile(three, 50.0))
        assertEquals(30L, percentile(three, 99.0))
        assertEquals(30L, percentile(three, 100.0))
    }

    @Test
    fun `the median of an even number of values is the lower middle one, not their mean`() {
        assertEquals(10L, percentile(longArrayOf(10, 20), 50.0))
        assertEquals(20L, percentile(longArrayOf(10, 20), 51.0))
    }

    @Test
    fun `a very small percentile is the lowest value`() {
        assertEquals(10L, percentile(longArrayOf(10, 20, 30), 0.001))
    }

    @Test
    fun `repeated values are counted each time`() {
        val values = longArrayOf(1, 1, 1, 9)

        assertEquals(1L, percentile(values, 75.0))
        assertEquals(9L, percentile(values, 76.0))
    }

    @Test
    fun `an empty array is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { percentile(LongArray(0), 50.0) }
    }

    @Test
    fun `a percent outside zero excluded to a hundred is rejected`() {
        for (percent in listOf(0.0, -1.0, 100.001, 200.0, Double.NaN)) {
            assertThrows(IllegalArgumentException::class.java, { percentile(longArrayOf(1, 2), percent) }, "p$percent")
        }
    }
}
