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
 * Nothing is thrown by the method itself, apart from a `NullPointerException` for a `null` argument. When assertions are
 * enabled (`-ea`) the cause may be a copy of that exception, of the same class and message, whose own cause is the
 * original: compare by type, or walk the causes.
 *
 * **Threading:** the source of truth and the `Supplier` of [write] run on threads of the library (`Dispatchers.Default`)
 * and must not block them: wrap blocking work in your own executor and return its stage.
 *
 * **Cancelling a future** cancels the wait, not the work of others: cancelling the future of [get] does not cancel the
 * load that other callers share.
 *
 * Cancelling the future of [invalidate] or [put], even right after the method returned it, does not stop the operation:
 * it still runs, on a thread of the library, and you no longer learn whether it failed. It may be applied after
 * operations on the same key that you ask for later: a cancelled [put] can land after a later [invalidate]. As for any
 * operation under way, closing before it has run can leave its change unsent.
 *
 * Cancelling the future of [write] or [writeAll] completes it as cancelled at once. If the operation had not started,
 * the block is never called and nothing changes. Otherwise the stage that the [Supplier] returned is not cancelled: the
 * keys are invalidated when that stage completes (never before, so that a `get` cannot store the old value again after
 * the invalidation), and the work behind the cancelled future lives until then. A stage that never completes keeps it
 * alive and the keys are never invalidated.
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
     * or its stage fails or is cancelled, the key is invalidated all the same and the future fails with that error. If the
     * future is cancelled, the key is invalidated when the stage completes.
     * The change must be committed inside the stage.
     *
     * In `remote` and `tiered` modes the future fails with [InvalidationFailedException] when the stage completed and
     * Valkey refuses to delete a key (data or permissions; a Valkey that does not answer is not an error). The change is
     * in the source of truth: do not run it again. The exception does not carry the result of the stage: keep it inside
     * the block if you need it. If the stage failed, the future fails with that error and a [SmartCacheException] of the
     * refusal is added to it as suppressed.
     */
    public fun <R> write(
        key: K,
        block: Supplier<out CompletionStage<out R>>,
    ): CompletableFuture<R>

    /** As [write], for several [keys], which must not be empty; it invalidates all of them. */
    public fun <R> writeAll(
        keys: Collection<K>,
        block: Supplier<out CompletionStage<out R>>,
    ): CompletableFuture<R>

    /**
     * As [SmartCache.invalidate]: call it after the change is committed. The future fails with [SmartCacheException] when
     * Valkey refuses the order.
     */
    public fun invalidate(key: K): CompletableFuture<Void?>

    /**
     * As [SmartCache.put]: stores [value] in the cache only, never in the source of truth. The future fails with
     * [SmartCacheException] when the value cannot be encoded or Valkey refuses the order.
     */
    public fun put(
        key: K,
        value: V,
    ): CompletableFuture<Void?>
}
