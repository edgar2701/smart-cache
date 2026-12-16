// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import java.time.Duration

// Puerto interno de Valkey (PLAN §5.6, Anexo A). Frontera con Glide: el resto del módulo solo ve esta interfaz.
// Esqueleto de T-R.1; la implementación es T-6.1 (adaptadores en el paquete `...valkey.glide`).

/** Puerto de comandos de Valkey (PLAN §5.6). `updatePassword` solo en el cliente de comandos. */
internal interface ValkeyCommands : AutoCloseable {
    suspend fun get(key: String): ByteArray?

    suspend fun set(
        key: String,
        value: ByteArray,
        ttlMillis: Long,
        onlyIfAbsent: Boolean,
    ): Boolean

    suspend fun unlink(keys: List<String>)

    suspend fun updatePassword(newPassword: CharArray)

    /** Una página de SCAN. `cursor = null` empieza; `ScanPage.nextCursor = null` indica fin. */
    suspend fun scanPage(
        cursor: ScanCursor?,
        pattern: String,
        count: Int,
    ): ScanPage

    suspend fun publish(
        channel: String,
        payload: ByteArray,
    )

    suspend fun subscribe(channel: String)

    /** No bloqueante; `null` si no hay mensaje. */
    fun tryNextMessage(): ByteArray?

    fun pendingMessageCount(): Int
}

/** Cursor de SCAN opaco: `GlideString` (standalone) o `ClusterScanCursor` (cluster). */
internal class ScanCursor(
    val token: Any,
)

/** Una página de SCAN (PLAN §5.6). */
internal data class ScanPage(
    val keys: List<String>,
    val nextCursor: ScanCursor?,
)

/** Modo de Valkey (PLAN §5.6). Público porque forma parte de `ValkeyConnection.Builder`. */
public enum class ValkeyMode { STANDALONE, CLUSTER }

/** Dirección de un nodo (PLAN §5.6). */
public data class HostAndPort(
    val host: String,
    val port: Int,
)

/** Ajustes de los clientes (PLAN Anexo A, T-6.1). `toString()` nunca muestra la contraseña. */
internal data class ValkeyClientSettings(
    val mode: ValkeyMode,
    val addresses: List<HostAndPort>,
    val tls: Boolean,
    val username: String?,
    val password: CharArray?,
    val requestTimeout: Duration?,
) {
    override fun toString(): String =
        "ValkeyClientSettings(mode=$mode, addresses=$addresses, tls=$tls, username=$username, " +
            "password=${if (password == null) "null" else "***"}, requestTimeout=$requestTimeout)"
}

/** Fábrica de clientes (PLAN Anexo A, T-6.1). */
internal interface ValkeyClientFactory {
    fun createCommandClient(settings: ValkeyClientSettings): ValkeyCommands

    fun createSubscriberClient(settings: ValkeyClientSettings): ValkeyCommands
}
