// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

/**
 * The latencies of one caller, in bounded memory: when full, every second sample is dropped and from then on only every
 * 2nd, 4th… operation is recorded. Not safe to share between threads.
 */
internal class Latencies(
    private val capacity: Int = 1 shl 16,
) {
    private var samples = LongArray(1 shl 10)
    private var size = 0
    private var stride = 1

    /** Every operation, recorded or not. */
    var count = 0L
        private set

    fun add(nanos: Long) {
        if (count++ % stride != 0L) return
        if (size == capacity) {
            for (index in 0 until size / 2) samples[index] = samples[index * 2]
            size /= 2
            stride *= 2
            // The operation at hand is a multiple of the new stride: capacity is even.
        }
        if (size == samples.size) samples = samples.copyOf(minOf(size * 2, capacity))
        samples[size++] = nanos
    }

    companion object {
        /** The samples of all [callers], in ascending order, each caller thinned to the widest stride. */
        fun merged(callers: List<Latencies>): LongArray {
            val widest = callers.maxOfOrNull { it.stride } ?: return LongArray(0)
            val thinned =
                callers.flatMap { caller ->
                    (0 until caller.size step widest / caller.stride).map { caller.samples[it] }
                }
            return thinned.toLongArray().also { it.sort() }
        }
    }
}
