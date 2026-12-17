// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.TestConstants
import io.github.edgar2701.smartcache.internal.EnvelopeFixtures.MAX_VALUE_BYTES
import io.github.edgar2701.smartcache.internal.EnvelopeFixtures.NOW_EPOCH_MILLIS
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.random.Random

// UT-FUZZ-ENVELOPE (ACCEPTANCE-TESTS.md; PLAN T-4.3, §7.2). Prueba en rojo: la primera llamada, Envelope.read, falla con
// TODO("T-4.3") fuera de cualquier aserción. Los seis resultados se producen con entradas concretas (garantiza que aparezcan) y
// después con mutaciones y bytes aleatorios. Semilla fija (TEST_RANDOM_SEED).
@Suppress("ktlint:standard:function-naming")
class UtFuzzEnvelopeRedTest {
    @Tag("UT-FUZZ-ENVELOPE")
    @Tag("RED")
    @Test
    fun UT_FUZZ_ENVELOPE_readNeverThrows_allSixOutcomesAppear() {
        // Primera llamada: TODO("T-4.3") de la lectura, fuera de cualquier aserción.
        Envelope.read(null, 0, MAX_VALUE_BYTES, emptyMap(), NOW_EPOCH_MILLIS)

        val payload = "{\"a\":1}".toByteArray()
        val valid = EnvelopeFixtures.raw(payload = payload)
        val seen = mutableSetOf<String>()

        fun observe(bytes: ByteArray?) {
            // read nunca debe lanzar: si lanza, la prueba falla aquí.
            seen += Envelope.read(bytes, 0, MAX_VALUE_BYTES, emptyMap(), NOW_EPOCH_MILLIS)::class.java.simpleName
        }

        // Los seis resultados con entradas concretas.
        observe(null)
        observe(EnvelopeFixtures.raw(flags = SmartCacheDefaults.ENVELOPE_FLAG_ABSENT, payload = ByteArray(0)))
        observe(EnvelopeFixtures.raw(expiresAt = NOW_EPOCH_MILLIS - 1, payload = payload))
        observe(valid)
        observe(EnvelopeFixtures.raw(magic = 0x54, payload = payload))
        observe(EnvelopeFixtures.raw(version = 2, payload = payload))

        // Mutaciones y bytes aleatorios de 0 a 512 bytes.
        val random = Random(TestConstants.TEST_RANDOM_SEED)
        val bases = listOf(valid, EnvelopeFixtures.raw(expiresAt = NOW_EPOCH_MILLIS + 1_000, payload = payload))
        repeat(TestConstants.TEST_OPERATION_COUNT) {
            val input =
                if (random.nextBoolean()) {
                    WireFixtures.mutate(bases[random.nextInt(bases.size)], random)
                } else {
                    random.nextBytes(random.nextInt(0, 513))
                }
            observe(input)
        }

        // Los sobres válidos sin mutar dan Valid.
        for (base in bases) {
            assertTrue(
                Envelope.read(base, 0, MAX_VALUE_BYTES, emptyMap(), NOW_EPOCH_MILLIS) is EnvelopeReadResult.Valid,
                "sobre válido sin mutar",
            )
        }

        // Cada uno de los seis resultados aparece al menos una vez.
        val expected = setOf("Valid", "Negative", "Absent", "Expired", "Corrupt", "Unsupported")
        assertTrue(seen.containsAll(expected), "resultados vistos: $seen; faltan: ${expected - seen}")
    }
}
