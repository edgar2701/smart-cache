// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** The value that is cached: the [version] of its key in the source and a payload that only takes room. */
@Serializable
internal data class Item(
    val version: Long,
    val payload: String,
)

/**
 * The source of truth, in memory. A load takes [delay], reads the version about half way through and has one of
 * [admitted] places while it lasts. A change takes no time.
 */
internal class VersionedSource(
    private val delay: Duration,
    admitted: Int,
    payloadBytes: Int,
) {
    private val places = Semaphore(admitted)
    private val payload = "x".repeat(payloadBytes)
    private val versions = ConcurrentHashMap<Long, Long>()
    private val begun = AtomicLong()

    /** The loads that began since the last [resetCalls], those still waiting for a place included. */
    val calls: Long get() = begun.get()

    suspend fun load(key: Long): Item {
        begun.incrementAndGet()
        return places.withPermit {
            // Whole milliseconds: `delay` rounds each wait up to one, so two halves of 2.5 ms would take 6 ms.
            val firstHalf = (delay.inWholeMilliseconds / 2).milliseconds
            delay(firstHalf)
            val version = versions[key] ?: 0L
            delay(delay - firstHalf)
            Item(version, payload)
        }
    }

    /** Returns the new version of [key]. */
    fun change(key: Long): Long = versions.merge(key, 1L, Long::plus)!!

    fun resetCalls() {
        begun.set(0)
    }
}
