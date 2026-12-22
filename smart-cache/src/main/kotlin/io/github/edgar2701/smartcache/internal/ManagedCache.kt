// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

/** What [io.github.edgar2701.smartcache.SmartCaches] needs from each of its caches, whatever the mode. */
internal interface ManagedCache {
    /**
     * A notice from another instance said that [encoded] changed (§3, "aviso recibido"): forget it here. Called on a
     * thread of the Valkey client; it never suspends. Only `tiered` caches receive notices.
     */
    fun onNotice(encoded: String) = Unit

    /** Releases what the cache holds in memory when the `SmartCaches` closes. */
    fun clear()

    /** Test probe: entries held in memory. */
    fun entryCount(): Long

    /** Test probe: loads in flight. */
    fun loadsInFlight(): Int

    /** Test probe: whether a thread waits for the lock of the mark of [encoded]. */
    fun hasThreadWaitingForMark(encoded: String): Boolean
}
