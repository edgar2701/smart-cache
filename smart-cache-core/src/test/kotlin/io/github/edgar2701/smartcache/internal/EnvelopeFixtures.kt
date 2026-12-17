// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Datos compartidos por UT-ENVELOPE y UT-FUZZ-ENVELOPE (PLAN §7.2). Sobre binario de cabecera fija de 13 bytes
// (SmartCacheDefaults.ENVELOPE_HEADER_BYTES) construido byte a byte, sin pasar por Envelope.write.
internal object EnvelopeFixtures {
    const val NOW_EPOCH_MILLIS: Long = 1_700_000_000_000L
    const val MAX_VALUE_BYTES: Int = 1_024

    fun raw(
        magic: Int = SmartCacheDefaults.ENVELOPE_MAGIC_BYTE,
        version: Int = SmartCacheDefaults.ENVELOPE_FORMAT_VERSION,
        flags: Int = 0,
        formatId: Int = 0,
        expiresAt: Long = 0L,
        compressorWireId: Int = 0,
        payload: ByteArray = byteArrayOf(1, 2, 3),
    ): ByteArray {
        val header = ByteBuffer.allocate(SmartCacheDefaults.ENVELOPE_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        header.put(magic.toByte())
        header.put(version.toByte())
        header.put(flags.toByte())
        header.putLong(expiresAt)
        header.put(compressorWireId.toByte())
        header.put(formatId.toByte())
        return header.array() + payload
    }
}
