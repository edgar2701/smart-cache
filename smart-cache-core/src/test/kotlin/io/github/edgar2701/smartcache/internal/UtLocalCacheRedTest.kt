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
        val cache = CaffeineLocalCache(clock, maximumEntries = 100L)
        cache.put("a", L1Entry("v1", 1), 10.seconds)
        assertEquals("v1", cache.getIfPresent("a")?.value)
        clock.nanos = 5.seconds.inWholeNanoseconds
        cache.put("a", L1Entry("v2", 1), 10.seconds) // la actualización cuenta el TTL desde este instante
        clock.nanos = 12.seconds.inWholeNanoseconds
        assertEquals("v2", cache.getIfPresent("a")?.value)
        clock.nanos = 16.seconds.inWholeNanoseconds
        assertNull(cache.getIfPresent("a"))

        // Peso leído de L1Entry.weight: 6 + 6 superan maximumWeight 10.
        val weighed = CaffeineLocalCache(ManualClock(), maximumWeight = 10L)
        weighed.put("a", L1Entry("x", 6), 10.seconds)
        weighed.put("b", L1Entry("y", 6), 10.seconds)
        weighed.cleanUp()
        val present = listOfNotNull(weighed.getIfPresent("a"), weighed.getIfPresent("b")).size
        assertEquals(1, present, "pesos 6 + 6 superan maximumWeight 10; deben quedar exactamente 1 entrada")

        // expireAfterRead = currentDuration: leer no amplía el TTL.
        val readClock = ManualClock()
        val readCache = CaffeineLocalCache(readClock, maximumEntries = 100L)
        readCache.put("a", L1Entry("v", 1), 10.seconds)
        readClock.nanos = 5.seconds.inWholeNanoseconds
        assertEquals("v", readCache.getIfPresent("a")?.value)
        readClock.nanos = 11.seconds.inWholeNanoseconds
        assertNull(readCache.getIfPresent("a"))

        // cleanUp() elimina las entradas vencidas. Limitación: la interfaz LocalCache no expone tamaño, así que aquí solo
        // se comprueba que la entrada vencida no se lee; el efecto de cleanUp() no es observable (PLAN-DEFECT-008).
        val cleanClock = ManualClock()
        val cleanCache = CaffeineLocalCache(cleanClock, maximumEntries = 100L)
        cleanCache.put("a", L1Entry("v", 1), 1.seconds)
        cleanClock.nanos = 2.seconds.inWholeNanoseconds
        cleanCache.cleanUp()
        assertNull(cleanCache.getIfPresent("a"))
    }
}
