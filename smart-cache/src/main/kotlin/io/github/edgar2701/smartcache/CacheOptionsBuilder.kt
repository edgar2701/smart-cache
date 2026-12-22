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
    /** Required, greater than zero. Lifetime of an entry; in `local` mode, its lifetime in memory. */
    public var ttl: Duration? = null

    /** Not supported in `local` mode. */
    public var localTtl: Duration? = null

    /** Not supported in `local` mode. */
    public var outageTtl: Duration? = null

    /** Greater than zero. Maximum number of entries in memory. Default 10 000. */
    public var maxEntries: Long = 10_000

    /** Greater than zero. A load that takes longer fails with [LoadTimeoutException]. Default 30 seconds. */
    public var loadTimeout: Duration = 30.seconds
}
