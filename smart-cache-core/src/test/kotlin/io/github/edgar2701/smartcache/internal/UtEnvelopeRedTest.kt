// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.internal.EnvelopeFixtures.MAX_VALUE_BYTES
import io.github.edgar2701.smartcache.internal.EnvelopeFixtures.NOW_EPOCH_MILLIS
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

// UT-ENVELOPE (ACCEPTANCE-TESTS.md; PLAN T-4.3, §7.2). Prueba en rojo: la primera llamada, Envelope.write, falla con TODO("T-4.3")
// fuera de cualquier aserción. Cubre round-trip binario y JSON con formatId 0, 1 y 2; expiresAt 0 ⇒ INFINITE; expiración con el
// reloj que recibe read (PLAN-DEFECT-018); daños (magic, truncado, versión, flags); y el sobre JSON sin re-serializar el payload.
@Suppress("ktlint:standard:function-naming")
class UtEnvelopeRedTest {
    @Tag("UT-ENVELOPE")
    @Tag("RED")
    @Test
    fun UT_ENVELOPE_roundTripJsonAndBinary_expiryAndDamage() {
        // Primera llamada: TODO("T-4.3") de la escritura, fuera de cualquier aserción.
        Envelope.write(0L, byteArrayOf(1), 0, null, MAX_VALUE_BYTES, false)

        // Round-trip binario y JSON con formatId 0, 1 y 2. El payload con espacios sirve para ver que no se re-serializa.
        val payload = "{ \"a\" : 1 }".toByteArray()
        for (formatId in listOf(0, 1, 2)) {
            val bytes = writtenBytes(Envelope.write(0L, payload, formatId, null, MAX_VALUE_BYTES, false))
            val valid = asValid(Envelope.read(bytes, formatId, MAX_VALUE_BYTES, emptyMap(), NOW_EPOCH_MILLIS), "formatId $formatId")
            assertArrayEquals(payload, valid.payload, "payload con formatId $formatId")
            assertEquals(Duration.INFINITE, valid.remainingTime, "expiresAt 0 es INFINITE (formatId $formatId)")
        }

        // Forma JSON exacta (§7.2): {"f":<formatId>,"e":<expiresAt>,"v":<payload>}, sin espacios añadidos.
        val json = writtenBytes(Envelope.write(0L, payload, 1, null, MAX_VALUE_BYTES, false))
        assertEquals("{\"f\":1,\"e\":0,\"v\":{ \"a\" : 1 }}", String(json, Charsets.UTF_8), "sobre JSON sin re-serializar")

        // Expiración con el reloj de read: restante = expiresAt − now; pasado ⇒ Expired.
        val future = writtenBytes(Envelope.write(NOW_EPOCH_MILLIS + 1_000, payload, 0, null, MAX_VALUE_BYTES, false))
        val validFuture = asValid(Envelope.read(future, 0, MAX_VALUE_BYTES, emptyMap(), NOW_EPOCH_MILLIS), "expiración futura")
        assertEquals(1_000.milliseconds, validFuture.remainingTime, "remainingTime = expiresAt − now")
        val past = writtenBytes(Envelope.write(NOW_EPOCH_MILLIS - 1, payload, 0, null, MAX_VALUE_BYTES, false))
        val expired = Envelope.read(past, 0, MAX_VALUE_BYTES, emptyMap(), NOW_EPOCH_MILLIS)
        assertTrue(expired is EnvelopeReadResult.Expired, "expiresAt pasado debe dar Expired: $expired")

        // Daños: magic, truncado, versión y flags.
        val good = EnvelopeFixtures.raw(payload = payload)
        assertTrue(
            Envelope.read(
                EnvelopeFixtures.raw(magic = 0x54, payload = payload),
                0,
                MAX_VALUE_BYTES,
                emptyMap(),
                NOW_EPOCH_MILLIS,
            ) is EnvelopeReadResult.Corrupt,
            "magic",
        )
        assertTrue(
            Envelope.read(good.copyOf(5), 0, MAX_VALUE_BYTES, emptyMap(), NOW_EPOCH_MILLIS) is EnvelopeReadResult.Corrupt,
            "truncado",
        )
        assertTrue(
            Envelope.read(
                EnvelopeFixtures.raw(version = 2),
                0,
                MAX_VALUE_BYTES,
                emptyMap(),
                NOW_EPOCH_MILLIS,
            ) is EnvelopeReadResult.Unsupported,
            "versión",
        )
        assertTrue(
            Envelope.read(
                EnvelopeFixtures.raw(flags = 0x04),
                0,
                MAX_VALUE_BYTES,
                emptyMap(),
                NOW_EPOCH_MILLIS,
            ) is EnvelopeReadResult.Unsupported,
            "flag reservado",
        )
    }

    private fun writtenBytes(result: EnvelopeWrite): ByteArray =
        (result as? EnvelopeWrite.Written)?.bytes ?: error("escritura no esperada: $result")

    private fun asValid(
        result: EnvelopeReadResult,
        what: String,
    ): EnvelopeReadResult.Valid {
        assertTrue(result is EnvelopeReadResult.Valid, "$what: se esperaba Valid, salió $result")
        return result as EnvelopeReadResult.Valid
    }
}
