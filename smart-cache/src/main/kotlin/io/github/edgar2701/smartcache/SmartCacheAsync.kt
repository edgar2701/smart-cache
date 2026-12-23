// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.function.Supplier

/**
 * A cache created with [SmartCachesAsync.cache]: the operations of [SmartCache] with futures. It has the same rules
 * about keys, closing and values shared by reference.
 *
 * **Errors** reach the future as it is: `join()` throws a `CompletionException` and `get()` an `ExecutionException`,
 * and the cause of both is the exception that [SmartCache] would throw (the exception of the source of truth, a
 * [LoadTimeoutException], an `IllegalArgumentException` for a bad key, an `IllegalStateException` after close, ...).
 * Nothing is thrown by the method itself, apart from a `NullPointerException` for a `null` argument.
 *
 * **Cancelling a future** cancels the wait, not the work of others: cancelling the future of [get] does not cancel the
 * load that other callers share; cancelling the future of [write] or [writeAll] does not cancel the stage that [Supplier]
 * returned, and the keys are invalidated all the same.
 */
public interface SmartCacheAsync<K : Any, V : Any> {
    /**
     * The cached value, loading it from the source of truth when it is not cached, as [SmartCache.get]. The future
     * completes with `null` when the source returns `null`.
     */
    public fun get(key: K): CompletableFuture<V?>

    /**
     * Calls [block] once, without retries, waits for the stage it returns and then invalidates [key], as
     * [SmartCache.write]. The future completes with the result of the stage, which is not cached. If [block] throws,
     * or its stage fails or is cancelled, the key is invalidated all the same and the future fails with that error.
     * The change must be committed inside the stage.
     */
    public fun <R> write(
        key: K,
        block: Supplier<CompletionStage<R>>,
    ): CompletableFuture<R>

    /** As [write], for several [keys], which must not be empty; it invalidates all of them. */
    public fun <R> writeAll(
        keys: Collection<K>,
        block: Supplier<CompletionStage<R>>,
    ): CompletableFuture<R>

    /** As [SmartCache.invalidate]: call it after the change is committed. */
    public fun invalidate(key: K): CompletableFuture<Void?>

    /** As [SmartCache.put]: stores [value] in the cache only, never in the source of truth. */
    public fun put(
        key: K,
        value: V,
    ): CompletableFuture<Void?>
}
