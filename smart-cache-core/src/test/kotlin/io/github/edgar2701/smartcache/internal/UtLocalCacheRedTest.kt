// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

// UT-LOCALCACHE (ACCEPTANCE-TESTS.md; PLAN T-2.2, PLAN-DEFECT-008). Prueba en rojo: falla por el primer TODO("T-2.2")
// de CaffeineLocalCache. El reloj inyectado es un MonotonicClock manual. El nombre del método lleva el ID para RedScan;
// ktlint no admite ese estilo de nombre, de ahí el @Suppress.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class UtLocalCacheRedTest {
    private class ManualClock : MonotonicClock {
        var nanos: Long = 0L

        override fun nowNanos(): Long = nanos
    }

    @Tag("UT-LOCALCACHE")
    @Tag("RED")
    @Test
    fun UT_LOCALCACHE_ttlWeightExpireAfterReadAndCleanUp() {
        // TTL por entrada: create, update y read.
        val clock = ManualClock()
        val cache = CaffeineLocalCache(clock, L1Limit.Entries(100L))
        cache.put("a", L1Entry("v1", 1), 10.seconds)
        assertEquals("v1", cache.getIfPresent("a")?.value)
        clock.nanos = 5.seconds.inWholeNanoseconds
        cache.put("a", L1Entry("v2", 1), 10.seconds) // la actualización cuenta el TTL desde este instante
        clock.nanos = 12.seconds.inWholeNanoseconds
        assertEquals("v2", cache.getIfPresent("a")?.value)
        clock.nanos = 16.seconds.inWholeNanoseconds
        assertNull(cache.getIfPresent("a"))

        // Peso leído de L1Entry.weight: 6 + 6 superan maximumWeight 10.
        val weighed = CaffeineLocalCache(ManualClock(), L1Limit.Weight(10L))
        weighed.put("a", L1Entry("x", 6), 10.seconds)
        weighed.put("b", L1Entry("y", 6), 10.seconds)
        weighed.cleanUp()
        val present = listOfNotNull(weighed.getIfPresent("a"), weighed.getIfPresent("b")).size
        assertEquals(1, present, "pesos 6 + 6 superan maximumWeight 10; deben quedar exactamente 1 entrada")

        // expireAfterRead = currentDuration: leer no amplía el TTL.
        val readClock = ManualClock()
        val readCache = CaffeineLocalCache(readClock, L1Limit.Entries(100L))
        readCache.put("a", L1Entry("v", 1), 10.seconds)
        readClock.nanos = 5.seconds.inWholeNanoseconds
        assertEquals("v", readCache.getIfPresent("a")?.value)
        readClock.nanos = 11.seconds.inWholeNanoseconds
        assertNull(readCache.getIfPresent("a"))

        // cleanUp() purga las entradas vencidas: estimatedSize() (PLAN-DEFECT-016) baja, y la viva sigue leyéndose.
        val cleanClock = ManualClock()
        val cleanCache = CaffeineLocalCache(cleanClock, L1Limit.Entries(100L))
        cleanCache.put("a", L1Entry("v", 1), 1.seconds)
        cleanCache.put("b", L1Entry("w", 1), 10.seconds)
        cleanClock.nanos = 2.seconds.inWholeNanoseconds
        val sizeBefore = cleanCache.estimatedSize()
        cleanCache.cleanUp()
        val sizeAfter = cleanCache.estimatedSize()
        assertTrue(sizeAfter < sizeBefore, "cleanUp() debe bajar estimatedSize: antes $sizeBefore, después $sizeAfter")
        assertEquals(1L, sizeAfter)
        assertNull(cleanCache.getIfPresent("a"))
        assertEquals("w", cleanCache.getIfPresent("b")?.value)
    }
}
