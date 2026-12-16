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

// AT-PR01, AT-PR03, AT-PR04 (ACCEPTANCE-TESTS.md; PLAN T-2.6). Pruebas en rojo. La causa inmediata es
// `CacheConfig.builder()`, con TODO("T-2.5"): T-2.5 está en el cierre de Depende de T-2.6 (PLAN-DEFECT-007). Los setters
// y la lectura de T-2.6 todavía no se ejercen. BALANCED no se prueba aquí. HIGH_THROUGHPUT aparece solo en AT-PR01, como
// perfil que el valor explícito debe superar. LARGE_PAYLOADS con su peso necesita maximumWeight (T-2.2, fuera del cierre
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
}
