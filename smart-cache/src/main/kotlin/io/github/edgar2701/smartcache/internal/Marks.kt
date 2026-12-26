// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 256 counters per cache; each key falls in one. A counter changes whenever something happens to its keys that a load
 * in flight must notice: `drop`, `put` and the recovery from an outage (§3.2). A load reads the counter before asking the source and stores its result
 * only if the counter did not change.
 *
 * Each counter has a lock, [withStripe], taken by whoever changes the counter and by the load when it stores: checking
 * the counter and storing are then one step, so a `put` that arrives in between is never overwritten or deleted.
 * The lock is never held across a suspension or a call to the source.
 */
internal class Marks {
    private val counters = AtomicLongArray(STRIPES)
    private val locks = Array(STRIPES) { ReentrantLock() }

    /** Marks open now. No mark is opened yet. */
    val openCount: Int get() = 0

    fun read(key: String): Long = counters.get(stripeOf(key))

    /** Runs [block] with the lock of [key]'s counter; the counter is only incremented inside it, through [bump]. */
    inline fun <T> withStripe(
        key: String,
        block: () -> T,
    ): T = lockOf(key).withLock(block)

    /** Increments the counter of [key]. Call it inside [withStripe]. */
    fun bump(key: String) {
        counters.incrementAndGet(stripeOf(key))
    }

    /**
     * Increments every counter, each under its own lock and one after the other (the recovery of §3.2): no lock is held
     * while another is taken.
     */
    fun bumpAll() {
        for (stripe in 0 until STRIPES) locks[stripe].withLock { counters.incrementAndGet(stripe) }
    }

    @PublishedApi
    internal fun lockOf(key: String): ReentrantLock = locks[stripeOf(key)]

    private fun stripeOf(key: String): Int {
        val hash = key.hashCode()
        return (hash xor (hash ushr 16)) and (STRIPES - 1)
    }

    private companion object {
        const val STRIPES = 256
    }
}
