// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

// Anexo A (PLAN §11.2, T-R.1). Doble de ValkeyCommands para las pruebas del adaptador de L2 y del bus (T-6.1): mapa y cola en
// memoria; no emula el protocolo. Stub en T-R.1: las firmas son las del puerto y los cuerpos son TODO.
internal class FakeValkeyCommands : ValkeyCommands {
    override suspend fun get(key: String): ByteArray? = TODO("T-6.1")

    override suspend fun set(
        key: String,
        value: ByteArray,
        ttlMillis: Long,
        onlyIfAbsent: Boolean,
    ): Boolean = TODO("T-6.1")

    override suspend fun unlink(keys: List<String>): Unit = TODO("T-6.1")

    override suspend fun updatePassword(newPassword: CharArray): Unit = TODO("T-6.1")

    /** `count` por página. */
    override suspend fun scanPage(
        cursor: ScanCursor?,
        pattern: String,
        count: Int,
    ): ScanPage = TODO("T-6.1")

    override suspend fun publish(
        channel: String,
        payload: ByteArray,
    ): Unit = TODO("T-6.1")

    override suspend fun subscribe(channel: String): Unit = TODO("T-6.1")

    override fun tryNextMessage(): ByteArray? = TODO("T-6.1")

    override fun pendingMessageCount(): Int = TODO("T-6.1")

    override fun close(): Unit = TODO("T-6.1")
}
