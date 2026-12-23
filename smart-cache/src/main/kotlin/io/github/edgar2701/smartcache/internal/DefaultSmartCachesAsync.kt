// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.CacheOptions
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCacheAsync
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.SmartCachesAsync
import kotlinx.coroutines.CoroutineScope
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
) : SmartCachesAsync {
    // Runs the operations of the futures. It owns no thread, so there is nothing to release in `close`.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun <K : Any, V : Any> cache(
        name: String,
        keyType: Class<K>,
        valueType: Class<V>,
        source: Function<K, CompletionStage<V?>>,
        options: CacheOptions,
    ): SmartCacheAsync<K, V> = create(name, keyType, valueType, null, source, options)

    override fun <K : Any, V : Any> cache(
        name: String,
        keyType: Class<K>,
        valueType: Class<V>,
        key: Function<K, String>,
        source: Function<K, CompletionStage<V?>>,
        options: CacheOptions,
    ): SmartCacheAsync<K, V> = create(name, keyType, valueType, key, source, options)

    private fun <K : Any, V : Any> create(
        name: String,
        keyType: Class<K>,
        valueType: Class<V>,
        key: Function<K, String>?,
        source: Function<K, CompletionStage<V?>>,
        options: CacheOptions,
    ): SmartCacheAsync<K, V> {
        val keyFunction: ((K) -> String)? = key?.let { function -> { k: K -> function.apply(k) } }
        val cache =
            caches.createCache<K, V>(
                name,
                keyFunction,
                { k -> source.apply(k).await() },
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
        block: Supplier<CompletionStage<R>>,
    ): CompletableFuture<R> = futureOf { cache.write(key) { awaitBlock(block) } }

    override fun <R> writeAll(
        keys: Collection<K>,
        block: Supplier<CompletionStage<R>>,
    ): CompletableFuture<R> {
        // A copy now: the caller may change its collection once this method returns.
        val all = ArrayList(keys)
        return futureOf {
            require(all.isNotEmpty()) { "keys must not be empty" }

            @Suppress("UNCHECKED_CAST")
            val others = all.drop(1).toTypedArray<Any>() as Array<K>
            cache.write(all.first(), *others) { awaitBlock(block) }
        }
    }

    override fun invalidate(key: K): CompletableFuture<Void?> = futureOf { cache.invalidate(key).let { null } }

    override fun put(
        key: K,
        value: V,
    ): CompletableFuture<Void?> = futureOf { cache.put(key, value).let { null } }

    /**
     * Calls the block and waits for its stage even if the caller cancels the future: the invalidation of `write` must come
     * after the change of the source, which is when the stage completes. Cancelling would invalidate while the change is
     * still running, and a `get` in between would store the old value again.
     */
    private suspend fun <R> awaitBlock(block: Supplier<CompletionStage<R>>): R {
        val stage = block.get()
        return withContext(NonCancellable) { stage.await() }
    }

    /**
     * Runs [operation] and completes the future with its result or its exception, as it is. Cancelling the future cancels
     * the coroutine, which is the caller's wait: the load of a `get` is not part of it, and a `write` invalidates in its
     * `NonCancellable` step.
     */
    private fun <T> futureOf(operation: suspend () -> T): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        val job =
            scope.launch {
                try {
                    future.complete(operation())
                } catch (failure: Throwable) {
                    future.completeExceptionally(failure)
                }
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
