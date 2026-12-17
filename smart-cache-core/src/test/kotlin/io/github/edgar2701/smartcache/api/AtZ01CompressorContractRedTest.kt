// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.CompressorRegistry
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// AT-Z01 (ACCEPTANCE-TESTS.md; PLAN T-2.7, PLAN-DEFECT-014 opción B). Prueba en rojo: la primera llamada, CompressorRegistry.register,
// falla con TODO("T-2.7") fuera de cualquier aserción. El registro es la única vía de validación; el archivo (T-5.1) solo produce la lista.
@Suppress("ktlint:standard:function-naming")
class AtZ01CompressorContractRedTest {
    @Tag("AT-Z01")
    @Tag("RED")
    @Test
    fun AT_Z01_compressorContract_wireIdRangeAndUniqueness() {
        // Primera llamada: TODO("T-2.7") del registro, fuera de cualquier aserción.
        CompressorRegistry.register(emptyList())

        for (wireId in listOf(0, 1, 2, 256)) {
            assertThrows(IllegalArgumentException::class.java) {
                CompressorRegistry.register(listOf(customCompressor(wireId)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            CompressorRegistry.register(listOf(customCompressor(3), customCompressor(3)))
        }
        assertDoesNotThrow { CompressorRegistry.register(listOf(customCompressor(3))) }
        assertDoesNotThrow { CompressorRegistry.register(listOf(customCompressor(255))) }
    }

    private fun customCompressor(id: Int): Compressor =
        object : Compressor {
            override val wireId: Int = id

            override fun compress(input: ByteArray): ByteArray = input

            override fun decompress(
                input: ByteArray,
                originalSize: Int,
            ): ByteArray = input
        }
}
