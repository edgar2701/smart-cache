// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import java.time.Duration
import kotlin.time.toKotlinDuration

/**
 * Options of one cache for [SmartCachesAsync.cache], with `java.time.Duration`. Immutable: each `with...` returns a new
 * instance. Start with [ttl]. They mean what the properties of [CacheOptionsBuilder] mean, including the defaults of
 * what is not set; nothing is validated here: an invalid value is rejected, with `IllegalArgumentException`, when the
 * cache is created.
 *
 * ```java
 * CacheOptions.ttl(Duration.ofMinutes(10)).withLocalTtl(Duration.ofSeconds(30)).withMaxEntries(5_000)
 * ```
 */
public class CacheOptions internal constructor(
    private val ttl: Duration,
    private val localTtl: Duration?,
    private val outageTtl: Duration?,
    private val maxEntries: Long?,
    private val loadTimeout: Duration?,
) {
    /** A copy with `localTtl` set (`tiered` only). */
    public fun withLocalTtl(localTtl: Duration): CacheOptions = CacheOptions(ttl, localTtl, outageTtl, maxEntries, loadTimeout)

    /** A copy with `outageTtl` set (`remote` and `tiered`). */
    public fun withOutageTtl(outageTtl: Duration): CacheOptions = CacheOptions(ttl, localTtl, outageTtl, maxEntries, loadTimeout)

    /** A copy with `maxEntries` set. */
    public fun withMaxEntries(maxEntries: Long): CacheOptions = CacheOptions(ttl, localTtl, outageTtl, maxEntries, loadTimeout)

    /** A copy with `loadTimeout` set. */
    public fun withLoadTimeout(loadTimeout: Duration): CacheOptions = CacheOptions(ttl, localTtl, outageTtl, maxEntries, loadTimeout)

    /** Copies what is set into [builder]; what is not set keeps its default. */
    internal fun applyTo(builder: CacheOptionsBuilder) {
        builder.ttl = ttl.toKotlinDuration()
        localTtl?.let { builder.localTtl = it.toKotlinDuration() }
        outageTtl?.let { builder.outageTtl = it.toKotlinDuration() }
        maxEntries?.let { builder.maxEntries = it }
        loadTimeout?.let { builder.loadTimeout = it.toKotlinDuration() }
    }

    public companion object {
        /** Options with the required `ttl` and everything else by default. */
        @JvmStatic
        public fun ttl(ttl: Duration): CacheOptions = CacheOptions(ttl, null, null, null, null)
    }
}
