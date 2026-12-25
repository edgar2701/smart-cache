// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Options of one cache, set in the lambda of [SmartCaches.cache]. Only [ttl] is required.
 *
 * Invalid values are rejected with [IllegalArgumentException] when the cache is created.
 */
public class CacheOptionsBuilder internal constructor() {
    /**
     * Required, greater than zero and finite. Lifetime of an entry: in `local` mode in memory, in `remote` and `tiered` modes in
     * Valkey.
     */
    @get:JvmSynthetic @set:JvmSynthetic
    public var ttl: Duration? = null

    /**
     * Only for `tiered` mode; `local` and `remote` reject it. Greater than zero and not above [ttl]: lifetime of an entry
     * in memory, and the longest an instance can serve an old value when a notice is lost. Default: the smaller of [ttl]
     * and one minute.
     */
    @get:JvmSynthetic @set:JvmSynthetic
    public var localTtl: Duration? = null

    /**
     * Greater than zero and not above [ttl]; `local` rejects it. While Valkey does not answer (the outage mode of
     * [SmartCaches.remote] and [SmartCaches.tiered]), what a `get` loads or a `put` stores stays in memory this long,
     * and so does what a `get` loads of a key whose deletion Valkey refused after an outage. In `tiered` it defaults to
     * [localTtl]. In `remote` it has no default: without it, every `get` of the outage asks the source of truth and
     * nothing is kept in memory.
     */
    @get:JvmSynthetic @set:JvmSynthetic
    public var outageTtl: Duration? = null

    /**
     * Greater than zero. Maximum number of entries in memory (per cache). Default 10 000. It bounds `local`, `tiered`,
     * and `remote` with [outageTtl], which keeps entries in memory only while Valkey does not answer, or for a key whose
     * deletion Valkey refused after an outage.
     */
    public var maxEntries: Long = 10_000

    /** Greater than zero. A load that takes longer fails with [LoadTimeoutException]. Default 30 seconds. */
    @get:JvmSynthetic @set:JvmSynthetic
    public var loadTimeout: Duration = 30.seconds
}
