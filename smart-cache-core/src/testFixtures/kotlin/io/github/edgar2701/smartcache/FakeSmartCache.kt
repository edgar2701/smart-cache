// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.api.BlockingSmartCache
import io.github.edgar2701.smartcache.api.CacheStats
import io.github.edgar2701.smartcache.api.DelicateSmartCacheApi
import io.github.edgar2701.smartcache.api.SmartCache
import kotlin.time.Duration

// Anexo A (PLAN §11.2, T-R.1). Caché falsa que registra llamadas y cancelaciones (AT-J06, AT-J07). Stub en T-R.1: las
// firmas son las de SmartCache y los cuerpos son TODO; el registro no está definido en el plan con más detalle.
public class FakeSmartCache<K : Any, V : Any> : SmartCache<K, V> {
    override suspend fun get(key: K): V? = TODO("T-R.1")

    override suspend fun get(
        key: K,
        loader: suspend (K) -> V?,
    ): V? = TODO("T-R.1")

    override suspend fun put(
        key: K,
        value: V,
        ttl: Duration?,
    ): Unit = TODO("T-R.1")

    override suspend fun invalidate(key: K): Unit = TODO("T-R.1")

    @DelicateSmartCacheApi
    override suspend fun invalidateAll(): Unit = TODO("T-R.1")

    override fun stats(): CacheStats = TODO("T-R.1")

    override fun asBlocking(): BlockingSmartCache<K, V> = TODO("T-R.1")
}
