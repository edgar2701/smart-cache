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
     * Required, greater than zero. Lifetime of an entry: in `local` mode in memory, in `remote` and `tiered` modes in
     * Valkey.
     */
    public var ttl: Duration? = null

    /**
     * Only for `tiered` mode; `local` and `remote` reject it. Greater than zero and not above [ttl]: lifetime of an entry
     * in memory, and the longest an instance can serve an old value when a notice is lost. Default: the smaller of [ttl]
     * and one minute.
     */
    public var localTtl: Duration? = null

    /**
     * Greater than zero and not above [ttl]. `local` rejects it; `remote` and `tiered` validate it (in `tiered` it
     * defaults to [localTtl]), but it has no effect until the outage mode arrives.
     */
    public var outageTtl: Duration? = null

    /**
     * Greater than zero. Maximum number of entries in memory (per cache) in `local` and `tiered`. Default 10 000. `remote`
     * keeps no entries in memory.
     */
    public var maxEntries: Long = 10_000

    /** Greater than zero. A load that takes longer fails with [LoadTimeoutException]. Default 30 seconds. */
    public var loadTimeout: Duration = 30.seconds
}
