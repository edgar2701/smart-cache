// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlin.time.Duration

/**
 * The shared store behind `remote` and `tiered`: bytes under text keys, with a lifetime. It knows
 * nothing about caches, marks or codecs. Every call is `suspend` and may throw [L2StoreException].
 */
internal interface L2Store {
    /** The bytes under [key], or `null` when there are none. */
    suspend fun get(key: String): ByteArray?

    /**
     * Stores [value] under [key] for [ttl]. With [onlyIfAbsent] (`SET ... NX`) nothing is written when the key already
     * holds a value. Returns whether the value was written.
     */
    suspend fun set(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
    ): Boolean

    /**
     * The `SET` of a load: as [set], for a value read from the source. Returns `false` when it was not written, which
     * includes not sent because [isCurrent] was `false` right before handing it to Valkey, or because another write of
     * [key] was uncompleted; neither is a failure.
     *
     * [isCurrent] may be called from any thread and must not block.
     */
    suspend fun setLoaded(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
        isCurrent: () -> Boolean,
    ): Boolean = set(key, value, ttl, onlyIfAbsent)

    /** Deletes [key]; deleting a missing key is not an error. */
    suspend fun delete(key: String)

    /**
     * Checks that Valkey answers, for the probe of the outage mode every 5 s (§3.2). Returns when it answers; throws
     * [L2StoreException] otherwise.
     */
    suspend fun probe()

    /** Gives the store the outage mode of its instance, for the orders that wait for their turn ([RequestLimiter]). */
    fun follow(gate: OutageGate) = Unit

    /** Releases the connection. Calling it again has no effect. */
    suspend fun close()
}

/**
 * An operation on L2 failed. [reason] is the simple class name of the underlying error and nothing else: GLIDE messages
 * can hold keys or values, so neither the message nor the cause of the original error is kept.
 */
internal class L2StoreException(
    val reason: String,
    val unavailable: Boolean,
    /** Not sent because the instance entered outage mode while the order waited for its turn ([RequestLimiter]). */
    val refusedByOutage: Boolean = false,
) : Exception("Valkey operation failed: $reason")
