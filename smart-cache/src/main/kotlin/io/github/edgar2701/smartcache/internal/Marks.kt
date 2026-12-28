// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The open marks of one cache. A load, and a `put` that may store in memory, opens a [Mark] of its key before it starts
 * and closes it when it ends; it stores its result only while the mark is current. A change of the key (`drop`, `put`)
 * or the recovery from an outage (§3.2) ends that; an expired `loadTimeout` ends only the mark of its own load. A mark
 * belongs to one key, so a change of another key discards nothing, and only keys with an open mark take memory. In
 * `local` a `put` needs no mark: it changes the key and stores in one step under the lock.
 *
 * Keys share 256 locks, [withStripe], taken by whoever changes the marks of a key and by whoever stores under one:
 * checking the mark and storing are then one step, so a `put` that arrives in between is never overwritten or deleted.
 * Sharing a lock only makes a thread wait. The lock is never held across a suspension or a call to the source.
 */
internal class Marks {
    /** Belongs to whoever opened it, which must [close] it. Once not current it never is again. */
    internal class Mark(
        val key: String,
    ) {
        /** Written only under the lock of the key; read also without it. */
        @Volatile
        var isCurrent = true
    }

    private val locks = Array(STRIPES) { ReentrantLock() }

    /**
     * For each lock, the current marks of its keys, guarded by it. A mark leaves as soon as it is not current: there is
     * nothing left to tell it.
     */
    private val current = Array(STRIPES) { HashMap<String, MutableList<Mark>>() }

    /** Test probe: keys with an open mark held in memory now. It takes one lock after the other, never two at once. */
    val openCount: Int get() = (0 until STRIPES).sumOf { locks[it].withLock { current[it].size } }

    fun open(key: String): Mark {
        val stripe = stripeOf(key)
        return locks[stripe].withLock {
            val mark = Mark(key)
            current[stripe].getOrPut(key) { ArrayList(1) }.add(mark)
            mark
        }
    }

    /** Runs [block] with a mark of [key] that is closed however [block] ends. */
    inline fun <T> during(
        key: String,
        block: (Mark) -> T,
    ): T {
        val mark = open(key)
        try {
            return block(mark)
        } finally {
            close(mark)
        }
    }

    /**
     * Idempotent. A closed mark is not current: nobody would tell it of a later change, and a SET still waiting in line
     * may ask after its load was cancelled.
     */
    fun close(mark: Mark) {
        val stripe = stripeOf(mark.key)
        locks[stripe].withLock {
            mark.isCurrent = false
            val marks = current[stripe][mark.key]
            if (marks != null && marks.remove(mark) && marks.isEmpty()) current[stripe].remove(mark.key)
        }
    }

    /** Runs [block] with the lock of [key]; [change] is only called inside it. */
    inline fun <T> withStripe(
        key: String,
        block: () -> T,
    ): T = lockOf(key).withLock(block)

    /**
     * Makes every open mark of [key] not current, except [keeping], which stays as it was: the mark of the `put` that
     * makes the change. Call it inside [withStripe].
     */
    fun change(
        key: String,
        keeping: Mark? = null,
    ) {
        val marksOfStripe = current[stripeOf(key)]
        val marks = marksOfStripe.remove(key) ?: return
        for (mark in marks) if (mark !== keeping) mark.isCurrent = false
        if (keeping != null && keeping.isCurrent) marksOfStripe[key] = arrayListOf(keeping)
    }

    /**
     * Makes every open mark not current, one lock after the other (the recovery of §3.2): no lock is held while another
     * is taken.
     */
    fun changeAll() {
        for (stripe in 0 until STRIPES) {
            locks[stripe].withLock {
                for (marks in current[stripe].values) marks.forEach { it.isCurrent = false }
                current[stripe].clear()
            }
        }
    }

    /**
     * Takes and releases every lock, one after the other: on return, every [withStripe] step that was under way when this
     * was called is over, and the later ones see what the caller wrote before it.
     */
    fun awaitStores() {
        for (lock in locks) lock.withLock {}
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
