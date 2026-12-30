// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.CacheOptions
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCacheAsync
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.SmartCachesAsync
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.function.Function
import java.util.function.Supplier
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * [SmartCachesAsync] over a [SmartCaches]: it turns `Class` into [KType], the functions of Java into `suspend` ones and
 * the `CompletionStage` of the consumer into a wait; options, names, keys and values are checked by [SmartCaches].
 */
internal class DefaultSmartCachesAsync(
    private val caches: SmartCaches,
    // Tests pass their own, to decide when an operation starts.
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : SmartCachesAsync {
    // Runs the operations of the futures. It owns no thread, so there is nothing to release in `close`.
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    override fun <K : Any, V : Any> cache(
        name: String,
        keyType: Class<K>,
        valueType: Class<V>,
        source: Function<in K, out CompletionStage<out V?>>,
        options: CacheOptions,
    ): SmartCacheAsync<K, V> = create(name, keyType, valueType, null, { k -> source.apply(k).await() }, options)

    override fun <K : Any, V : Any> cache(
        name: String,
        keyType: Class<K>,
        valueType: Class<V>,
        key: Function<in K, String>,
        source: Function<in K, out CompletionStage<out V?>>,
        options: CacheOptions,
    ): SmartCacheAsync<K, V> = create(name, keyType, valueType, { k -> key.apply(k) }, { k -> source.apply(k).await() }, options)

    private fun <K : Any, V : Any> create(
        name: String,
        keyType: Class<K>,
        valueType: Class<V>,
        key: ((K) -> String)?,
        source: suspend (K) -> V?,
        options: CacheOptions,
    ): SmartCacheAsync<K, V> {
        val cache =
            caches.createCache<K, V>(
                name,
                key,
                source,
                { options.applyTo(this) },
                ClassType(keyType.kotlin),
                ClassType(valueType.kotlin),
            )
        return DefaultSmartCacheAsync(cache, scope)
    }

    override fun close() = caches.close()
}

private class DefaultSmartCacheAsync<K : Any, V : Any>(
    private val cache: SmartCache<K, V>,
    private val scope: CoroutineScope,
) : SmartCacheAsync<K, V> {
    override fun get(key: K): CompletableFuture<V?> = futureOf { cache.get(key) }

    override fun <R> write(
        key: K,
        block: Supplier<out CompletionStage<out R>>,
    ): CompletableFuture<R> = futureOf(handover = OrderHandover()) { cache.write(key) { awaitBlock(block) } }

    override fun <R> writeAll(
        keys: Collection<K>,
        block: Supplier<out CompletionStage<out R>>,
    ): CompletableFuture<R> {
        // A copy now: the caller may change its collection once this method returns.
        val all = ArrayList(keys)
        return futureOf(handover = OrderHandover()) {
            require(all.isNotEmpty()) { "keys must not be empty" }

            @Suppress("UNCHECKED_CAST")
            val others = all.drop(1).toTypedArray<Any>() as Array<K>
            cache.write(all.first(), *others) { awaitBlock(block) }
        }
    }

    override fun invalidate(key: K): CompletableFuture<Void?> = orderOf { cache.invalidate(key) }

    override fun put(
        key: K,
        value: V,
    ): CompletableFuture<Void?> = orderOf { cache.put(key, value) }

    /**
     * [futureOf] an [operation] that changes the cache: it runs even if the future is cancelled before it starts, which
     * would otherwise leave the old value until `ttl`. `ATOMIC` guarantees that start, on a thread of the dispatcher and
     * not of the caller. Once started, nothing before the drop and the order suspends in a way that can be cancelled, and
     * the order itself runs apart from this coroutine ([OutageMode.apart]).
     */
    @OptIn(DelicateCoroutinesApi::class)
    private fun orderOf(operation: suspend () -> Unit): CompletableFuture<Void?> =
        futureOf(CoroutineStart.ATOMIC, OrderHandover()) {
            operation()
            null
        }

    /**
     * Calls the block and waits for its stage even if the caller cancels the future: the invalidation of `write` must come
     * after the change of the source, which is when the stage completes. Cancelling would invalidate while the change is
     * still running, and a `get` in between would store the old value again.
     */
    private suspend fun <R> awaitBlock(block: Supplier<out CompletionStage<out R>>): R {
        val stage = block.get()
        return withContext(NonCancellable) { stage.await() }
    }

    /**
     * Runs [operation] and completes the future with its result or its exception, as it is. Cancelling the future cancels
     * the coroutine, which is the caller's wait: the load of a `get` is not part of it, and a `write` invalidates in its
     * `NonCancellable` step. With the default [start], a future cancelled before the coroutine starts runs nothing.
     * With a [handover], a failed order whose outcome the future refuses, because it was cancelled or completed from
     * outside (`orTimeout`), is logged: also when that outcome is a result, that of a `write` whose deletion Valkey
     * refused.
     */
    private fun <T> futureOf(
        start: CoroutineStart = CoroutineStart.DEFAULT,
        handover: OrderHandover? = null,
        operation: suspend () -> T,
    ): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        val job =
            scope.launch(handover ?: EmptyCoroutineContext, start) {
                val taken =
                    try {
                        future.complete(operation())
                    } catch (failure: Throwable) {
                        future.completeExceptionally(failure)
                    }
                // Outside the `try`: what this throws must not reach the future, nor call it twice.
                if (!taken) handover?.unclaimed?.invoke()
            }
        future.whenComplete { _, _ -> if (future.isCancelled) job.cancel() }
        return future
    }
}

/** Waits for this stage. A `CompletionException` that only wraps the failure of a dependent stage is removed. */
private suspend fun <T> CompletionStage<T>.await(): T =
    suspendCancellableCoroutine { continuation ->
        whenComplete { value, failure ->
            if (failure == null) {
                continuation.resume(value)
            } else {
                val cause = failure.cause
                continuation.resumeWithException(if (failure is CompletionException && cause != null) cause else failure)
            }
        }
    }

/** The type of a class with no type arguments: all the library reads from a [KType] of Java is its class. */
private class ClassType(
    override val classifier: KClass<*>,
) : KType {
    override val arguments = emptyList<kotlin.reflect.KTypeProjection>()
    override val isMarkedNullable = false
    override val annotations = emptyList<Annotation>()
}
