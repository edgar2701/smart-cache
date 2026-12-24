// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Expiry
import com.github.benmanes.caffeine.cache.Ticker
import java.util.concurrent.Executor
import kotlin.time.Duration

/**
 * L1: Caffeine behind a small interface. Every entry has its own lifetime, because the `tiered` and outage modes store
 * with different ones; `local` uses the `ttl` of the cache for all of them.
 */
internal class LocalCache(
    maxEntries: Long,
    ticker: Ticker,
    executor: Executor,
) {
    private class Entry(
        val value: Any,
        val ttlNanos: Long,
    )

    private object EntryExpiry : Expiry<String, Entry> {
        override fun expireAfterCreate(
            key: String,
            value: Entry,
            currentTime: Long,
        ): Long = value.ttlNanos

        override fun expireAfterUpdate(
            key: String,
            value: Entry,
            currentTime: Long,
            currentDuration: Long,
        ): Long = value.ttlNanos

        override fun expireAfterRead(
            key: String,
            value: Entry,
            currentTime: Long,
            currentDuration: Long,
        ): Long = currentDuration
    }

    private val cache =
        Caffeine
            .newBuilder()
            .maximumSize(maxEntries)
            .expireAfter(EntryExpiry)
            .ticker(ticker)
            .executor(executor)
            .build<String, Entry>()

    fun getIfPresent(key: String): Any? = cache.getIfPresent(key)?.value

    fun put(
        key: String,
        value: Any,
        ttl: Duration,
    ) {
        cache.put(key, Entry(value, ttl.inWholeNanoseconds))
    }

    fun invalidate(key: String) {
        cache.invalidate(key)
    }

    fun invalidateAll() {
        cache.invalidateAll()
        cache.cleanUp()
    }

    /** Entries in memory after pending maintenance, expired ones included until Caffeine purges them. */
    fun entryCount(): Long {
        cache.cleanUp()
        return cache.estimatedSize()
    }
}
