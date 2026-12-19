// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.Compressor
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

// AT-S04 (ACCEPTANCE-TESTS.md; PLAN T-4.3, §7.2). Prueba en rojo: la primera llamada, Envelope.read, falla con TODO("T-4.3")
// fuera de cualquier aserción. Los sobres se construyen byte a byte según la cabecera de §7.2. El caso de control (JSON válido)
// evita que un clasificador que devuelve siempre Corrupt pase la prueba.
@Suppress("ktlint:standard:function-naming")
class AtS04EnvelopeRedTest {
    private val nowEpochMillis: Long = 1_700_000_000_000L

    @Tag("AT-S04")
    @Tag("RED")
    @Test
    fun AT_S04_envelopeUnknownMagicVersionFlagsOrFormat_classifiedCorrectly() {
        // Primera llamada: TODO("T-4.3") de la lectura, fuera de cualquier aserción.
        Envelope.read(null, 0, 1, emptyMap(), nowEpochMillis)

        val maxValueBytes = 1_024

        assertClass(EnvelopeReadResult.Corrupt::class.java, envelope(magic = 0x54), 0, maxValueBytes, "magic erróneo")
        assertClass(EnvelopeReadResult.Unsupported::class.java, envelope(version = 2), 0, maxValueBytes, "versión 2")
        assertClass(EnvelopeReadResult.Unsupported::class.java, envelope(flags = 0x04), 0, maxValueBytes, "bit 2 activo")
        assertClass(EnvelopeReadResult.Unsupported::class.java, envelope(flags = 0x80), 0, maxValueBytes, "bit 7 activo")
        assertClass(
            EnvelopeReadResult.Corrupt::class.java,
            envelope().copyOf(5),
            0,
            maxValueBytes,
            "truncado",
        )
        assertClass(
            EnvelopeReadResult.Corrupt::class.java,
            envelope(payload = ByteArray(maxValueBytes + SmartCacheDefaults.ENVELOPE_OVERHEAD_MAX_BYTES)),
            0,
            maxValueBytes,
            "mayor que maxValueBytes + ENVELOPE_OVERHEAD_MAX_BYTES",
        )
        assertClass(
            EnvelopeReadResult.Unsupported::class.java,
            envelope(formatId = 2),
            0,
            maxValueBytes,
            "formatId 2 leído con un códec de formatId 0",
        )
        assertClass(
            EnvelopeReadResult.Negative::class.java,
            envelope(flags = SmartCacheDefaults.ENVELOPE_FLAG_ABSENT, payload = ByteArray(0)),
            0,
            maxValueBytes,
            "bit 1 (ABSENT) es válido y da Negative",
        )
        // El bit 0 (COMPRESSED) es válido con un compresor registrado (§6.7.2: payload = uvarint(tamaño) + comprimido,
        // compressorWireId = wireId del compresor). El compresor de prueba es la identidad: 0x03 es uvarint(3).
        val compressedPayload = byteArrayOf(0x03, 1, 2, 3)
        val compressed = envelope(flags = SmartCacheDefaults.ENVELOPE_FLAG_COMPRESSED, compressorWireId = 1, payload = compressedPayload)
        val compressedResult = Envelope.read(compressed, 0, maxValueBytes, mapOf(1 to identityCompressor(1)), nowEpochMillis)
        assertTrue(
            compressedResult is EnvelopeReadResult.Valid &&
                (compressedResult.flags and SmartCacheDefaults.ENVELOPE_FLAG_COMPRESSED) != 0 &&
                compressedResult.compressorWireId == 1,
            "bit 0 con compresor 1 registrado debe dar Valid con el bit activo: $compressedResult",
        )

        // JSON (§7.2, forma exacta): {"f":<formatId>,"e":<expiresAt>,"v":<payload>}
        assertClass(EnvelopeReadResult.Valid::class.java, jsonEnvelope("1", "0", "42"), 1, maxValueBytes, "control: JSON válido")
        assertClass(
            EnvelopeReadResult.Corrupt::class.java,
            "{ \"f\":1,\"e\":0,\"v\":42}".toByteArray(),
            1,
            maxValueBytes,
            "JSON con espacios",
        )
        assertClass(
            EnvelopeReadResult.Corrupt::class.java,
            "{\"e\":0,\"f\":1,\"v\":42}".toByteArray(),
            1,
            maxValueBytes,
            "JSON con los campos en otro orden",
        )
        assertClass(
            EnvelopeReadResult.Unsupported::class.java,
            jsonEnvelope("2", "0", "42"),
            1,
            maxValueBytes,
            "JSON con f distinto del formatId del códec",
        )
    }

    private fun assertClass(
        expected: Class<out EnvelopeReadResult>,
        bytes: ByteArray,
        codecFormatId: Int,
        maxValueBytes: Int,
        what: String,
    ) {
        val result = Envelope.read(bytes, codecFormatId, maxValueBytes, emptyMap(), nowEpochMillis)
        assertTrue(expected.isInstance(result), "$what: se esperaba ${expected.simpleName}, salió $result")
    }

    private fun envelope(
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

    /** Compresor de prueba de identidad: comprimir y descomprimir devuelven los mismos bytes. */
    private fun identityCompressor(id: Int): Compressor =
        object : Compressor {
            override val wireId: Int = id

            override fun compress(input: ByteArray): ByteArray = input

            override fun decompress(
                input: ByteArray,
                originalSize: Int,
            ): ByteArray = input
        }

    private fun jsonEnvelope(
        f: String,
        e: String,
        v: String,
    ): ByteArray = "{\"f\":$f,\"e\":$e,\"v\":$v}".toByteArray()
}
