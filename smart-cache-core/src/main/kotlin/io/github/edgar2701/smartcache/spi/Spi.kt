// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.spi

// SPI de L2 y del bus de invalidación (PLAN §5.6, Anexo A). Esqueleto de T-R.1: normativo, sin cuerpos.

public enum class SetMode { ALWAYS, IF_ABSENT }

public interface L2Store : AutoCloseable {
    public suspend fun get(key: String): ByteArray?

    /** Returns true if the value was written, false if [SetMode.IF_ABSENT] found an existing key. */
    public suspend fun set(
        key: String,
        value: ByteArray,
        ttlMillis: Long,
        mode: SetMode,
    ): Boolean

    /** Idempotente. */
    public suspend fun delete(key: String)

    /** SCAN + UNLINK por lotes; O(keyspace). */
    public suspend fun deleteByPrefix(prefix: String)
}

/** Sin bloquear. */
public fun interface BusListener {
    public fun onMessage(payload: ByteArray)
}

public interface InvalidationBus : AutoCloseable {
    /** Returns once the subscription is confirmed; throws otherwise. Delivers sequentially to [listener]. */
    public suspend fun start(listener: BusListener)

    /** Returns when the transport accepted the payload; throws on failure. */
    public suspend fun publish(payload: ByteArray)
}
