// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api.java

import io.github.edgar2701.smartcache.api.CacheConfig
import io.github.edgar2701.smartcache.api.CacheStats
import io.github.edgar2701.smartcache.api.Codec
import io.github.edgar2701.smartcache.api.KeyCodec
import io.github.edgar2701.smartcache.api.ManagerHealth
import io.github.edgar2701.smartcache.api.ManagerStats
import io.github.edgar2701.smartcache.api.PubSubManagerConfig
import io.github.edgar2701.smartcache.api.TtlOnlyManagerConfig
import io.github.edgar2701.smartcache.spi.InvalidationBus
import io.github.edgar2701.smartcache.spi.L2Store
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.function.Consumer
import java.util.function.Function

// Fachada Java (PLAN §5.3, paquete api.java). Sin lambdas de Kotlin. Esqueleto de T-R.1; los cuerpos son T-2.5.

/** Caché asíncrona para Java. Cancelar el `CompletableFuture` devuelto no cancela la carga compartida (PLAN §5.3). */
public interface AsyncSmartCache<K, V> {
    public fun get(key: K): CompletionStage<V?>

    public fun get(
        key: K,
        loader: Function<K, CompletionStage<V?>>,
    ): CompletionStage<V?>

    public fun put(
        key: K,
        value: V,
    ): CompletionStage<Void>

    public fun put(
        key: K,
        value: V,
        ttl: Duration,
    ): CompletionStage<Void>

    public fun invalidate(key: K): CompletionStage<Void>

    public fun invalidateAll(): CompletionStage<Void>

    public fun stats(): CacheStats
}

/** Gestor asíncrono para Java (PLAN §5.3). */
public interface AsyncSmartCacheManager : AutoCloseable {
    public fun start(): CompletionStage<Void>

    public fun <K : Any, V : Any> cache(
        name: String,
        keyCodec: KeyCodec<K>,
        valueCodec: Codec<V>,
    ): AsyncSmartCache<K, V>

    public fun <K : Any, V : Any> cache(
        name: String,
        keyCodec: KeyCodec<K>,
        valueCodec: Codec<V>,
        config: CacheConfig<K, V>,
    ): AsyncSmartCache<K, V>

    public fun health(): ManagerHealth

    public fun stats(): ManagerStats

    override fun close()
}

/** Builder del manager asíncrono PUBSUB (PLAN §5.3). Los setters se escriben a mano (no hay `@JvmOverloads` en interfaces). */
public interface AsyncSmartCacheManagerBuilder {
    public fun configure(configure: Consumer<PubSubManagerConfig.Builder>): AsyncSmartCacheManagerBuilder

    public fun build(): AsyncSmartCacheManager
}

/** Builder TTL_ONLY: sin setters de canal (PLAN §5.3, §6.7.4). */
public interface AsyncTtlOnlyManagerBuilder {
    public fun configure(configure: Consumer<TtlOnlyManagerConfig.Builder>): AsyncTtlOnlyManagerBuilder

    public fun build(): AsyncSmartCacheManager
}

/** Fábricas de la fachada Java (PLAN §5.3, ADR-030). `keyPrefix` es obligatorio en ambas. */
public object SmartCacheManagers {
    @JvmStatic
    public fun builder(
        l2Store: L2Store,
        invalidationBus: InvalidationBus,
        keyPrefix: String,
    ): AsyncSmartCacheManagerBuilder = TODO("T-2.5")

    @JvmStatic
    public fun ttlOnlyBuilder(
        l2Store: L2Store,
        keyPrefix: String,
    ): AsyncTtlOnlyManagerBuilder = TODO("T-2.5")
}
