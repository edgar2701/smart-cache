// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.L1Limit
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// AT-PR01, AT-PR03, AT-PR04, AT-PR05, AT-PR06, AT-N05, UT-PROFILE (ACCEPTANCE-TESTS.md; PLAN T-2.6). Pruebas en rojo. La
// causa inmediata es
// `CacheConfig.builder()`, con TODO("T-2.5"): T-2.5 está en el cierre de Depende de T-2.6 (PLAN-DEFECT-007). Los setters
// y la lectura de T-2.6 todavía no se ejercen. BALANCED no se prueba aquí. HIGH_THROUGHPUT aparece solo en AT-PR01, como
// perfil que el valor explícito debe superar. Limitación aceptada por el mantenedor (2026-12-17, revisión de la PR #28): HIGH_THROUGHPUT
// no fija `minCompressionSizeBytes` (§5.6), así que AT-PR01 no distingue un perfil que pisara el valor explícito; se mantiene la fila.
// LARGE_PAYLOADS con su peso necesita maximumWeight (T-2.2, fuera del cierre
// de T-2.6; PLAN-DEFECT-011).
// El nombre de cada método lleva el ID para RedScan; ktlint no admite ese estilo de nombre, de ahí el @Suppress.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class ProfileConfigRedTest {
    @Tag("AT-PR01")
    @Tag("RED")
    @Test
    fun AT_PR01_explicitValueWins_overProfile() {
        val explicitFirst = CacheConfig.builder<String, String>()
        explicitFirst.minCompressionSizeBytes(100)
        explicitFirst.profile(CacheProfile.HIGH_THROUGHPUT)
        assertEquals(100, explicitFirst.build().minCompressionSizeBytes)

        val profileFirst = CacheConfig.builder<String, String>()
        profileFirst.profile(CacheProfile.HIGH_THROUGHPUT)
        profileFirst.minCompressionSizeBytes(100)
        assertEquals(100, profileFirst.build().minCompressionSizeBytes)
    }

    @Tag("AT-PR03")
    @Tag("RED")
    @Test
    fun AT_PR03_largePayloadsProfile_requiresMaximumWeight() {
        val builder = CacheConfig.builder<String, String>()
        builder.profile(CacheProfile.LARGE_PAYLOADS)
        assertThrows(IllegalArgumentException::class.java) { builder.build() }
    }

    @Tag("AT-PR04")
    @Tag("RED")
    @Test
    fun AT_PR04_simpleJsonProfile_equalsSection6_6() {
        val config = CacheConfig.builder<String, String>().build()
        assertEquals(CacheProfile.SIMPLE_JSON, config.profile)
        assertEquals(L1Limit.Entries(SmartCacheDefaults.DEFAULT_L1_MAXIMUM_ENTRIES), config.l1Limit)
        assertEquals(SmartCacheDefaults.DEFAULT_MAX_VALUE_BYTES, config.maxValueBytes)
        assertEquals(SmartCacheDefaults.DEFAULT_MIN_COMPRESSION_SIZE_BYTES, config.minCompressionSizeBytes)
        assertEquals(30.seconds, config.l1Ttl)
        assertEquals(10.minutes, config.l2Ttl)
        assertEquals(5.seconds, config.loadTimeout)
        assertNull(config.compressor)
        assertNull(config.negativeCacheTtl)
    }

    @Tag("AT-N05")
    @Tag("RED")
    @Test
    fun AT_N05_negativeCacheTtl_outsideRange_isRejected() {
        val zero = CacheConfig.builder<String, String>()
        zero.negativeCacheTtl(0.seconds)
        assertThrows(IllegalArgumentException::class.java) { zero.build() }

        val tooLong = CacheConfig.builder<String, String>()
        tooLong.l2Ttl(10.minutes)
        tooLong.negativeCacheTtl(11.minutes)
        assertThrows(IllegalArgumentException::class.java) { tooLong.build() }
    }

    @Tag("AT-PR05")
    @Tag("RED")
    @Test
    fun AT_PR05_profileTable_matchesSection5_6() {
        // Fixture: tabla de §5.6. `minCompressionSizeBytes` sin valor en el perfil (—) rige el defecto.
        for (profile in CacheProfile.entries) {
            val large = profile == CacheProfile.LARGE_PAYLOADS
            val builder = CacheConfig.builder<String, String>()
            builder.profile(profile)
            if (large) builder.maximumWeight(1_000_000L, Weigher { _, value -> value.length })
            val config = builder.build()

            assertEquals(30.seconds, config.l1Ttl, "l1Ttl de $profile")
            assertEquals(10.minutes, config.l2Ttl, "l2Ttl de $profile")
            assertEquals(if (large) 16 * 1024 * 1024 else 1024 * 1024, config.maxValueBytes, "maxValueBytes de $profile")
            val minCompression =
                when (profile) {
                    CacheProfile.BALANCED -> 2_048
                    CacheProfile.LARGE_PAYLOADS -> 16_384
                    else -> SmartCacheDefaults.DEFAULT_MIN_COMPRESSION_SIZE_BYTES
                }
            assertEquals(minCompression, config.minCompressionSizeBytes, "minCompressionSizeBytes de $profile")
            assertEquals(if (large) 10.seconds else 5.seconds, config.loadTimeout, "loadTimeout de $profile")
            assertEquals(
                if (large) L1Limit.Weight(1_000_000L) else L1Limit.Entries(10_000L),
                config.l1Limit,
                "límite de L1 de $profile",
            )
            assertNull(config.compressor, "compresor de $profile")
            assertNull(config.negativeCacheTtl, "ausencias de $profile")
        }
    }

    @Tag("AT-PR06")
    @Tag("RED")
    @Test
    fun AT_PR06_profilesStoreNoNullsByDefault() {
        for (profile in CacheProfile.entries) {
            val builder = CacheConfig.builder<String, String>()
            builder.profile(profile)
            if (profile == CacheProfile.LARGE_PAYLOADS) builder.maximumWeight(1_000_000L, Weigher { _, value -> value.length })
            assertNull(builder.build().negativeCacheTtl, "ausencias nulas en $profile")
        }
        // Activar la caché de ausencias exige un valor explícito: ningún perfil la enciende por sí solo.
        val explicit = CacheConfig.builder<String, String>()
        explicit.profile(CacheProfile.BALANCED)
        explicit.negativeCacheTtl(1.minutes)
        assertEquals(1.minutes, explicit.build().negativeCacheTtl)
    }

    @Tag("UT-PROFILE")
    @Tag("RED")
    @Test
    fun UT_PROFILE_explicitWins_overProfile_overSimpleJson() {
        // Sin perfil rige SIMPLE_JSON: la configuración coincide con SIMPLE_JSON explícito.
        val noProfile = CacheConfig.builder<String, String>()
        val simpleJson = CacheConfig.builder<String, String>()
        simpleJson.profile(CacheProfile.SIMPLE_JSON)
        val implicitConfig = noProfile.build()
        val explicitConfig = simpleJson.build()
        assertEquals(explicitConfig.l1Limit, implicitConfig.l1Limit)
        assertEquals(explicitConfig.l1Ttl, implicitConfig.l1Ttl)
        assertEquals(explicitConfig.loadTimeout, implicitConfig.loadTimeout)
        assertEquals(explicitConfig.maxValueBytes, implicitConfig.maxValueBytes)
        assertEquals(explicitConfig.minCompressionSizeBytes, implicitConfig.minCompressionSizeBytes)

        // Un valor explícito gana aunque el perfil se fije después (el orden no importa).
        val lateProfile = CacheConfig.builder<String, String>()
        lateProfile.loadTimeout(1.seconds)
        lateProfile.maximumWeight(1_000_000L, Weigher { _, value -> value.length })
        lateProfile.profile(CacheProfile.LARGE_PAYLOADS)
        assertEquals(1.seconds, lateProfile.build().loadTimeout)

        // HIGH_THROUGHPUT rellena los mismos campos de L1, TTL y tamaños que SIMPLE_JSON (§5.6).
        val highThroughput = CacheConfig.builder<String, String>()
        highThroughput.profile(CacheProfile.HIGH_THROUGHPUT)
        val high = highThroughput.build()
        assertEquals(explicitConfig.l1Limit, high.l1Limit)
        assertEquals(explicitConfig.loadTimeout, high.loadTimeout)
        assertEquals(explicitConfig.maxValueBytes, high.maxValueBytes)
        assertEquals(explicitConfig.minCompressionSizeBytes, high.minCompressionSizeBytes)
    }
}
