// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.CacheOptions
import io.github.edgar2701.smartcache.SmartCacheAsync
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.SmartCachesAsync
import java.util.concurrent.CompletionStage
import java.util.function.Function

internal class DefaultSmartCachesAsync(
    private val caches: SmartCaches,
) : SmartCachesAsync {
    override fun <K : Any, V : Any> cache(
        name: String,
        keyType: Class<K>,
        valueType: Class<V>,
        source: Function<K, CompletionStage<V?>>,
        options: CacheOptions,
    ): SmartCacheAsync<K, V> = TODO()

    override fun <K : Any, V : Any> cache(
        name: String,
        keyType: Class<K>,
        valueType: Class<V>,
        key: Function<K, String>,
        source: Function<K, CompletionStage<V?>>,
        options: CacheOptions,
    ): SmartCacheAsync<K, V> = TODO()

    override fun close() = caches.close()
}
