// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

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
    @Tag("AT-S04")
    @Tag("RED")
    @Test
    fun AT_S04_envelopeUnknownMagicVersionFlagsOrFormat_classifiedCorrectly() {
        // Primera llamada: TODO("T-4.3") de la lectura, fuera de cualquier aserción.
        Envelope.read(null, 0, 1, emptyMap())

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
        // El bit 0 (COMPRESSED) es válido: un sobre con ese bit nunca es Unsupported. Con compressorWireId 0 la forma es
        // inconsistente, así que el resultado esperado es Corrupt; la prueba exige solo que no sea Unsupported.
        val compressedFlag =
            Envelope.read(envelope(flags = SmartCacheDefaults.ENVELOPE_FLAG_COMPRESSED), 0, maxValueBytes, emptyMap())
        assertTrue(compressedFlag !is EnvelopeReadResult.Unsupported, "bit 0 (COMPRESSED) no debe ser Unsupported: $compressedFlag")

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
        val result = Envelope.read(bytes, codecFormatId, maxValueBytes, emptyMap())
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

    private fun jsonEnvelope(
        f: String,
        e: String,
        v: String,
    ): ByteArray = "{\"f\":$f,\"e\":$e,\"v\":$v}".toByteArray()
}
