// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.RedStubs
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// AT-PR02 (ACCEPTANCE-TESTS.md; PLAN T-5.1, PLAN-DEFECT-011). Prueba en rojo: la primera llamada, smartCacheManager, falla
// con TODO("T-5.1"). El caso negativo necesita el manager (cache(...) valida los compresores registrados).
@Suppress("ktlint:standard:function-naming")
class AtPr02ProfileCompressionRedTest {
    @Tag("AT-PR02")
    @Tag("RED")
    @Test
    fun AT_PR02_profilesDoNotEnableCompression() {
        // Primera llamada: TODO("T-5.1") del manager, fuera de cualquier aserción.
        val manager = smartCacheManager(RedStubs.l2, RedStubs.bus, "demo")

        for (profile in listOf(CacheProfile.BALANCED, CacheProfile.LARGE_PAYLOADS)) {
            val builder = CacheConfig.builder<String, String>()
            builder.profile(profile)
            if (profile == CacheProfile.LARGE_PAYLOADS) builder.maximumWeight(1_000_000L, Weigher { _, value -> value.length })
            val config = builder.build()
            config.validate(emptySet())
            assertNull(config.compressor, "compresor en $profile")
        }

        // NEG: una caché que pide un compresor no registrado ⇒ IllegalStateException que nombra el compresor.
        val unregistered =
            object : Compressor {
                override val wireId: Int = 3

                override fun compress(input: ByteArray): ByteArray = input

                override fun decompress(
                    input: ByteArray,
                    originalSize: Int,
                ): ByteArray = input
            }
        val error =
            assertThrows(IllegalStateException::class.java) {
                manager.cache("users", KeyCodecs.string(), StringCodec()) { compressor(unregistered) }
            }
        assertTrue(error.message.orEmpty().contains("wireId"), "el mensaje debe nombrar el compresor: ${error.message}")
    }
}
