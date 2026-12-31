// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

/**
 * The changes that have returned, to tell old reads: a read is old if it started after a change of its key returned and
 * gives a lower version. Safe to share between threads. [clock] must not go backwards.
 */
internal class OldValues(
    private val clock: () -> Long,
) {
    private class Change(
        val version: Long,
        val returnedAt: Long,
    )

    // For each key, ascending both by version and by time: a change that returns after one with a higher version adds
    // nothing, because every read it would make old is already old, and for longer.
    private val changes = HashMap<Long, ArrayList<Change>>()

    /** Takes the time under the same lock that records it, so a read that starts later finds it. */
    @Synchronized
    fun changeReturned(
        key: Long,
        version: Long,
    ) {
        val ofKey = changes.getOrPut(key) { ArrayList() }
        if (ofKey.isEmpty() || ofKey.last().version < version) ofKey.add(Change(version, clock()))
    }

    /**
     * For how long the value of a read of [key] that started at [startedAt] and gave [version] had been old when it
     * started, counted from the first newer change that returned; null if it was not old.
     */
    @Synchronized
    fun ageOfRead(
        key: Long,
        startedAt: Long,
        version: Long,
    ): Long? {
        val ofKey = changes[key] ?: return null
        val found = ofKey.binarySearch { it.version.compareTo(version) }
        val firstNewer = ofKey.getOrNull(if (found >= 0) found + 1 else -found - 1) ?: return null
        return (startedAt - firstNewer.returnedAt).takeIf { it > 0 }
    }
}
