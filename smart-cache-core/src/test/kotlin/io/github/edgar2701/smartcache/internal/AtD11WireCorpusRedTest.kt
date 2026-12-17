// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// AT-D11 (ACCEPTANCE-TESTS.md; PLAN T-4.1, §7.3). Prueba en rojo: la primera llamada, WireCodec.decode, falla con TODO("T-4.1")
// fuera de cualquier aserción. El corpus está en src/test/resources/wire-corpus; decode no debe lanzar en ningún archivo.
@Suppress("ktlint:standard:function-naming")
class AtD11WireCorpusRedTest {
    @Tag("AT-D11")
    @Tag("RED")
    @Test
    fun AT_D11_wireCodec_strictGrammar_neverThrows() {
        // Primera llamada: TODO("T-4.1") del códec, fuera de cualquier aserción.
        WireCodec.decode(ByteArray(0))

        val corpus = WireFixtures.loadCorpus()
        assertTrue(
            corpus.size >= WireFixtures.MIN_CORPUS_FILES,
            "corpus con ${corpus.size} archivos; se exigen ${WireFixtures.MIN_CORPUS_FILES}",
        )
        for ((name, bytes) in corpus) {
            val expected = if (name.startsWith("01-")) "FUTURE_VERSION" else "MALFORMED"
            assertEquals(WireDecodeResult.Ignored(expected), WireCodec.decode(bytes), name)
        }
        for (message in WireFixtures.validMessages()) {
            assertEquals(
                WireDecodeResult.Ok(message),
                WireCodec.decode(WireCodec.encode(message)),
                "round-trip de ${message.type}",
            )
        }
    }
}
