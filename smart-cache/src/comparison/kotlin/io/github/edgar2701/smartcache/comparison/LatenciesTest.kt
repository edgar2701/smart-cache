// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class LatenciesTest {
    private fun latencies(
        values: LongProgression,
        capacity: Int = 1 shl 16,
    ) = Latencies(capacity).also { own -> values.forEach(own::add) }

    private fun repeated(
        value: Long,
        times: Int,
        capacity: Int = 1 shl 16,
    ) = Latencies(capacity).also { own -> repeat(times) { own.add(value) } }

    @Test
    fun `without operations there is nothing`() {
        val none = Latencies()

        assertEquals(0L, none.count)
        assertArrayEquals(LongArray(0), Latencies.merged(listOf(none)))
    }

    @Test
    fun `few values are all kept, sorted, whoever recorded them`() {
        val one = Latencies().also { it.add(30) }
        val other =
            Latencies().also {
                it.add(10)
                it.add(20)
            }

        val merged = Latencies.merged(listOf(one, other))

        assertArrayEquals(longArrayOf(10, 20, 30), merged)
        assertEquals(20L, percentile(merged, 50.0))
        assertEquals(30L, percentile(merged, 99.0))
    }

    @Test
    fun `more values than the first block, under the capacity, are all kept`() {
        val merged = Latencies.merged(listOf(latencies(1L..5_000L)))

        assertArrayEquals(LongArray(5_000) { it + 1L }, merged)
    }

    @Test
    fun `when full, what is left is evenly spaced and every operation is still counted`() {
        val full = latencies(1L..4L, capacity = 4)
        assertArrayEquals(longArrayOf(1, 2, 3, 4), Latencies.merged(listOf(full)))

        full.add(5)
        assertArrayEquals(longArrayOf(1, 3, 5), Latencies.merged(listOf(full)))

        for (value in 6L..9L) full.add(value)
        assertArrayEquals(longArrayOf(1, 5, 9), Latencies.merged(listOf(full)))
        assertEquals(9L, full.count)
    }

    @Test
    fun `thinning a uniform ramp keeps about the same p50 and p99`() {
        val own = latencies(1L..100_000L, capacity = 1_000)

        val merged = Latencies.merged(listOf(own))

        assertEquals(100_000L, own.count)
        assertTrue(merged.size in 500..1_000, "kept: ${merged.size}")
        assertTrue(abs(percentile(merged, 50.0) - 50_000) <= 1_000, "p50: ${percentile(merged, 50.0)}")
        assertTrue(abs(percentile(merged, 99.0) - 99_000) <= 1_000, "p99: ${percentile(merged, 99.0)}")
    }

    // A caller with a hundred times the operations of another has a wider stride. Each operation must weigh the same:
    // the share of each caller in the samples is its share of the operations, up to one sample of rounding.
    @Test
    fun `callers with very different numbers of operations weigh by their operations`() {
        for (slowOnes in listOf(500, 1_500, 20_000)) {
            val fast = repeated(10, 100_000, capacity = 1_024)
            val slow = repeated(1_000, slowOnes, capacity = 1_024)

            for (callers in listOf(listOf(fast, slow), listOf(slow, fast))) {
                val merged = Latencies.merged(callers)

                val share = merged.count { it == 1_000L }.toDouble() / merged.size
                val expected = slowOnes.toDouble() / (100_000 + slowOnes)
                assertTrue(abs(share - expected) <= 1.5 / merged.size, "$slowOnes slow: $share, not $expected")
                assertEquals(if (expected > 0.01) 1_000L else 10L, percentile(merged, 99.0), "p99 with $slowOnes")
                assertEquals(10L, percentile(merged, 50.0), "p50 with $slowOnes")
            }
        }
    }
}
