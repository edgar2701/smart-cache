// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.api.java.AsyncSmartCacheManager
import kotlin.time.Duration

// Esqueleto de T-R.1 (PLAN §5.2, Anexo A). Las firmas son normativas; los cuerpos no triviales son stubs con su tarea.

/** Gestor de cachés en modo PUBSUB o TTL_ONLY (PLAN §5.2). Se crea con `smartCacheManager(...)`. */
public interface SmartCacheManager : AutoCloseable {
    public suspend fun start()

    public fun <K : Any, V : Any> cache(
        name: String,
        keyCodec: KeyCodec<K>,
        valueCodec: Codec<V>,
        configure: CacheConfig.Builder<K, V>.() -> Unit = {},
    ): SmartCache<K, V>

    public val health: ManagerHealth

    public fun stats(): ManagerStats

    public fun asAsync(): AsyncSmartCacheManager
}

/** Caché de un manager. Los valores guardados en L1 se comparten: tratarlos como inmutables (PLAN §5.1). */
public interface SmartCache<K : Any, V : Any> {
    /** L1 → L2; sin *loader*. */
    public suspend fun get(key: K): V?

    /** Lectura con *read-through*. Un `null` del *loader* no se cachea salvo con `negativeCacheTtl` (PLAN §5.1). */
    public suspend fun get(
        key: K,
        loader: suspend (K) -> V?,
    ): V?

    /** Escribe en L2 y en L1. `ttl ≤ 0` o `ttl > l2Ttl` ⇒ `IllegalArgumentException` (AT-C04). */
    @JvmSynthetic
    public suspend fun put(
        key: K,
        value: V,
        ttl: Duration? = null,
    )

    public suspend fun invalidate(key: K)

    /** O(keyspace) y no atómica (D-20, D-40). */
    @DelicateSmartCacheApi
    public suspend fun invalidateAll()

    public fun stats(): CacheStats

    /** KDoc: NO usar en event loops ni dentro de corrutinas. */
    public fun asBlocking(): BlockingSmartCache<K, V>
}

/** Equivalente bloqueante de [SmartCache] (PLAN §5.2, T-5.3). */
public interface BlockingSmartCache<K : Any, V : Any> {
    public fun get(key: K): V?

    public fun get(
        key: K,
        loader: (K) -> V?,
    ): V?

    public fun put(
        key: K,
        value: V,
        ttl: Duration? = null,
    )

    public fun invalidate(key: K)

    @DelicateSmartCacheApi
    public fun invalidateAll()

    public fun stats(): CacheStats
}

/** Códec de valores (PLAN §5.2 y §5.4). `formatId` define el formato de los bytes (D-33). */
public interface Codec<V> {
    public fun encode(value: V): ByteArray

    public fun decode(bytes: ByteArray): V

    /** OPAQUE (0, por defecto), JSON (1), PROTOBUF (2) o 3..255 propios. Fuera de 0..255 ⇒ `IllegalArgumentException`. */
    public val formatId: Int get() = WireFormats.OPAQUE
}

/** Constantes de `formatId` (PLAN §5.2, §6.6). */
public object WireFormats {
    public const val OPAQUE: Int = 0
    public const val JSON: Int = 1
    public const val PROTOBUF: Int = 2
    public const val CUSTOM_MIN: Int = 3
}

/** Codifica una clave en una cadena de como máximo `MAX_KEY_BYTES` bytes. */
public interface KeyCodec<K> {
    public fun encode(key: K): String
}

/** Token de tipo propio (PLAN §5.2, M-4). La implementación real se escribe en T-2.4. */
public abstract class TypeRef<T> {
    /** Tipo genérico capturado de la subclase anónima (PLAN §5.2, T-2.4). */
    public val type: java.lang.reflect.Type get() = TODO("T-2.4")
}

public fun interface CacheListener {
    public fun onEvent(event: CacheEvent)
}

public enum class ReadFailurePolicy { FAIL_OPEN, FAIL_CLOSED }

public enum class WriteFailurePolicy { FAIL_OPEN, FAIL_CLOSED }

/** Perfiles de configuración (PLAN §5.5, DM-31). Ningún perfil activa compresión (DM-43). */
public enum class CacheProfile { SIMPLE_JSON, BALANCED, HIGH_THROUGHPUT, LARGE_PAYLOADS }

/** Estado de salud del manager (PLAN §5.6). */
public sealed interface ManagerHealth {
    public data object Healthy : ManagerHealth

    public data class Degraded(
        public val reason: DegradedReason,
    ) : ManagerHealth
}

public enum class DegradedReason { GAP_STORM, SILENCE, STARTUP_UNCONFIRMED, COORDINATOR_OVERFLOW }

@RequiresOptIn(level = RequiresOptIn.Level.WARNING)
public annotation class DelicateSmartCacheApi

/** Modo PUBSUB (ADR-030): `keyPrefix` es parámetro posicional obligatorio (D-39). T-5.1. */
public fun smartCacheManager(
    l2Store: io.github.edgar2701.smartcache.spi.L2Store,
    invalidationBus: io.github.edgar2701.smartcache.spi.InvalidationBus,
    keyPrefix: String,
    configure: PubSubManagerConfig.Builder.() -> Unit = {},
): SmartCacheManager = TODO("T-5.1")

/** Modo TTL_ONLY (PLAN §6.7.4, D-40), interno: se activa desde el archivo (DM-44). T-5.8. */
internal fun ttlOnlyCacheManager(
    l2Store: io.github.edgar2701.smartcache.spi.L2Store,
    keyPrefix: String,
    configure: TtlOnlyManagerConfig.Builder.() -> Unit = {},
): SmartCacheManager = TODO("T-5.8")
