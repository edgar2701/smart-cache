// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlin.time.Duration

/** What [io.github.edgar2701.smartcache.SmartCaches] needs from each of its caches, whatever the mode. */
internal interface ManagedCache {
    /** The name of the cache, for the leftover or undeleted keys of the outage mode; only caches with L2 have them. */
    val name: String get() = ""

    /** The `ttl` of the cache: how long the retries of a leftover or undeleted key of it last. */
    val ttl: Duration get() = Duration.ZERO

    /** §3's `drop` of one key, after a retried `DEL` of it was accepted. */
    fun dropKey(encoded: String) = Unit

    /**
     * A notice from another instance said that [encoded] changed (§3, "notice received"): forget it here. Called on a
     * thread of the Valkey client; it never suspends. Only `tiered` caches receive notices.
     */
    fun onNotice(encoded: String) = Unit

    /** Releases what the cache holds in memory when the `SmartCaches` closes. */
    fun clear()

    /** Step 2 of the recovery from an outage (§3.2), first half: changes every open mark, one lock at a time. */
    fun changeAllMarks() = Unit

    /**
     * Step 2 of the recovery, second half, after [changeAllMarks] of every cache: detaches the loads in flight and
     * empties the memory. In this order, a load that began before the marks changed can no longer store anything.
     */
    fun clearAfterOutage() = Unit

    /**
     * Empties the memory again after the switch to normal mode, for what a later load of the outage stored before it.
     * Unlike [clearAfterOutage], the loads in flight are not detached: their values come from the source, and the check
     * of the outage mode made when storing already stops those of the outage from keeping theirs. It may also remove a
     * value that a `put` stored during a new outage that began meanwhile: its key stays pending, so only an entry of the
     * memory is lost.
     */
    fun clearStoredDuringOutage() = Unit

    /** Test probe: entries held in memory. */
    fun entryCount(): Long

    /** Test probe: loads in flight. */
    fun loadsInFlight(): Int

    /** Test probe: keys with an open mark held in memory now (§3). */
    fun openMarks(): Int

    /** Test probe: whether a thread waits for the lock of the mark of [encoded]. */
    fun hasThreadWaitingForMark(encoded: String): Boolean
}
