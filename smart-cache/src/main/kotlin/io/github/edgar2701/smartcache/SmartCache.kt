// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

/**
 * A named cache created with [SmartCaches.cache].
 *
 * Values are shared by reference: they must be immutable. **`ByteArray` values are never copied** (neither on `put`
 * nor on `get`, in any mode): do not modify an array after you pass it to [put] or after you get it from [get]. After
 * [SmartCaches.close], every operation throws
 * [IllegalStateException] and [write] does not run its block.
 *
 * Every operation checks the text of each key first (`toString()` or the `key` function of the cache): an empty text,
 * or one with a lone UTF-16 surrogate (half of a pair), throws [IllegalArgumentException] before the source, memory or
 * Valkey are touched, and [write] does not run its block. A valid pair, such as an emoji, is accepted. The message of
 * the exception does not hold the key.
 */
public interface SmartCache<K : Any, V : Any> {
    /**
     * Returns the cached value, loading it from the source of truth when it is not cached.
     *
     * Concurrent calls for the same key share a single load. A `null` from the source is returned and not
     * stored. If the source throws, every caller waiting on that load gets the same exception the source threw,
     * unwrapped; if the load exceeds `loadTimeout` they get a [LoadTimeoutException]. Nothing is stored in either
     * case. A `CancellationException` thrown by the source (a `withTimeout` inside it, or a cancel of the load's own
     * job) is the one exception that arrives wrapped: callers get the same [SmartCacheException], with that exception
     * as its `cause`, so that they do not take it for a cancellation of their own. Cancelling one caller throws its
     * own `CancellationException`, unwrapped, and does not cancel the load.
     */
    public suspend fun get(key: K): V?

    /**
     * Runs [block] once, without retries, and then invalidates [key] and [otherKeys], also when [block] fails or
     * is cancelled. Returns the result of [block] without caching it. The original error is rethrown unwrapped, a
     * `CancellationException` included, since [block] runs in the caller's coroutine; an error raised by the
     * invalidation is added to it as suppressed.
     *
     * The change must be committed inside [block]. Inside a transaction that is still open, invalidate after the
     * commit with [invalidate].
     *
     * In `remote` and `tiered` modes, throws [InvalidationFailedException] when [block] completed and Valkey refuses to
     * delete a key (data or permissions; a Valkey that does not answer is not an error). The change is in the source of
     * truth: do not run [block] again. Valkey may keep the old value until its `ttl`; the library tries to delete the
     * key again in the background until Valkey accepts it or `ttl` passes, and meanwhile this instance does not read it
     * from Valkey: it asks the source and, with `outageTtl` (in `tiered` it is `localTtl` by default), keeps what it
     * loads in memory for that time. The keys are retried one at a time, in rounds that start 5 s after the previous
     * one ends. At most 100 000 changed keys are tracked: beyond that, a key is not retried and this instance can read
     * its old value from Valkey until `ttl`. The exception does not carry the result of [block]: keep it inside the
     * block if you need it. Every key is tried even if one fails. If [block] failed, its error is thrown and a
     * [SmartCacheException] of the refusal is added to it as suppressed.
     *
     * A `write` made inside [block], on another cache, throws [InvalidationFailedException] too, and that cuts [block]
     * short. So catching it does not prove that [block] got to its end, and what [block] committed before that `write`
     * stays committed.
     *
     * Cancelling the caller does not stop the invalidation: it happens, and `write` returns after it.
     */
    public suspend fun <R> write(
        key: K,
        vararg otherKeys: K,
        block: suspend () -> R,
    ): R

    /**
     * Removes [key] from the cache and discards any load of it that is in flight. Call it after the change is committed.
     *
     * In `remote` and `tiered` modes, throws [SmartCacheException] when Valkey refuses the order (data or permissions;
     * a Valkey that does not answer is not an error): Valkey may keep the old value until its `ttl`. The library tries
     * to delete the key again in the background, and meanwhile this instance does not read it from Valkey, as [write]
     * explains, with the same limit.
     *
     * Once the order is given, cancelling the caller only ends its wait: the order is sent all the same, and a later
     * failure of it is logged.
     */
    public suspend fun invalidate(key: K)

    /**
     * Stores [value] under [key] in the cache only, never in the source of truth. A load in flight does not overwrite it.
     *
     * In `remote` and `tiered` modes, throws [SmartCacheException] when the value cannot be encoded, or when Valkey
     * refuses the order (data or permissions; a Valkey that does not answer is not an error). When Valkey refuses the
     * store, the library tries to delete the key in the background, and meanwhile this instance does not read it from
     * Valkey, as [write] explains, with the same limit.
     *
     * Once the order is given, cancelling the caller does not undo it: the value is stored all the same.
     */
    public suspend fun put(
        key: K,
        value: V,
    )
}
