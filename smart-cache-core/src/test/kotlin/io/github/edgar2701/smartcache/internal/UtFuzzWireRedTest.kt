// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.TestConstants
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.random.Random

// UT-FUZZ-WIRE (ACCEPTANCE-TESTS.md; PLAN T-4.1, §7.3). Prueba en rojo: la primera llamada, WireCodec.decode, falla con
// TODO("T-4.1") fuera de cualquier aserción. Semilla fija (TEST_RANDOM_SEED) para que la mutación sea reproducible.
@Suppress("ktlint:standard:function-naming")
class UtFuzzWireRedTest {
    @Tag("UT-FUZZ-WIRE")
    @Tag("RED")
    @Test
    fun UT_FUZZ_WIRE_decodeNeverThrows_validMessagesStayOk() {
        // Primera llamada: TODO("T-4.1") del códec, fuera de cualquier aserción.
        WireCodec.decode(ByteArray(0))

        val random = Random(TestConstants.TEST_RANDOM_SEED)
        val seeds: List<ByteArray> =
            WireFixtures.validMessages().map { WireCodec.encode(it) } +
                WireFixtures.loadCorpus().map { it.second }
        repeat(TestConstants.TEST_OPERATION_COUNT) {
            val base = seeds[random.nextInt(seeds.size)]
            // decode no debe lanzar con ninguna mutación: si lanza, la prueba falla aquí.
            WireCodec.decode(WireFixtures.mutate(base, random))
        }
        for (message in WireFixtures.validMessages()) {
            assertEquals(
                WireDecodeResult.Ok(message),
                WireCodec.decode(WireCodec.encode(message)),
                "mensaje válido sin mutar de tipo ${message.type}",
            )
        }
    }
}
