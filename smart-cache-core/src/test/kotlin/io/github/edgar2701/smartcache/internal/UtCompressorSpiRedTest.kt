// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.Compressor
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// UT-COMPRESSOR-SPI (ACCEPTANCE-TESTS.md; PLAN T-2.7, PLAN-DEFECT-014 opción B). Prueba en rojo: la primera llamada, CompressorRegistry.register,
// falla con TODO("T-2.7") fuera de cualquier aserción. Cubre también wireId 1 aceptado solo para OfficialCompressor.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class UtCompressorSpiRedTest {
    @Tag("UT-COMPRESSOR-SPI")
    @Tag("RED")
    @Test
    fun UT_COMPRESSOR_SPI_wireIdRulesAndUniqueness() {
        // Primera llamada: TODO("T-2.7") del registro, fuera de cualquier aserción.
        CompressorRegistry.register(emptyList())

        for (wireId in listOf(0, 2, 256)) {
            assertThrows(IllegalArgumentException::class.java) {
                CompressorRegistry.register(listOf(customCompressor(wireId)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            CompressorRegistry.register(listOf(customCompressor(1)))
        }
        assertDoesNotThrow { CompressorRegistry.register(listOf(officialCompressor())) }
        assertDoesNotThrow { CompressorRegistry.register(listOf(customCompressor(3))) }
        assertDoesNotThrow { CompressorRegistry.register(listOf(customCompressor(255))) }
        assertThrows(IllegalArgumentException::class.java) {
            CompressorRegistry.register(listOf(customCompressor(3), customCompressor(3)))
        }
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

    private fun officialCompressor(): OfficialCompressor =
        object : OfficialCompressor {
            override val wireId: Int = 1

            override fun compress(input: ByteArray): ByteArray = input

            override fun decompress(
                input: ByteArray,
                originalSize: Int,
            ): ByteArray = input
        }
}
