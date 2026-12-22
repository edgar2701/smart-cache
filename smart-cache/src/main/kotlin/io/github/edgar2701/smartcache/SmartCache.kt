// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

/**
 * A named cache created with [SmartCaches.cache].
 *
 * Values are shared by reference: they must be immutable. After [SmartCaches.close], every operation throws
 * [IllegalStateException] and [write] does not run its block.
 */
public interface SmartCache<K : Any, V : Any> {
    /**
     * Returns the cached value, loading it from the source of truth when it is not cached.
     *
     * Concurrent calls for the same key share a single load. A `null` from the source is returned and not
     * stored. If the source throws, every caller waiting on that load gets the same exception, unwrapped; if the
     * load exceeds `loadTimeout` they get a [LoadTimeoutException]. Nothing is stored in either case.
     * Cancelling one caller does not cancel the load.
     */
    public suspend fun get(key: K): V?

    /**
     * Runs [block] once, without retries, and then invalidates [key] and [otherKeys], also when [block] fails or
     * is cancelled. Returns the result of [block] without caching it. The original error is rethrown; an error
     * raised by the invalidation is added to it as suppressed.
     *
     * The change must be committed inside [block]. Inside a transaction that is still open, invalidate after the
     * commit with [invalidate].
     */
    public suspend fun <R> write(
        key: K,
        vararg otherKeys: K,
        block: suspend () -> R,
    ): R

    /** Removes [key] from the cache and discards any load of it that is in flight. Call it after the change is committed. */
    public suspend fun invalidate(key: K)

    /** Stores [value] under [key] in the cache only, never in the source of truth. A load in flight does not overwrite it. */
    public suspend fun put(
        key: K,
        value: V,
    )
}
