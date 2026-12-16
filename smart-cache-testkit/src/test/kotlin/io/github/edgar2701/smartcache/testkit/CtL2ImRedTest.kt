// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.testkit

import io.github.edgar2701.smartcache.L2StoreContract
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.spi.L2Store
import io.github.edgar2701.smartcache.spi.SetMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// CT-L2-IM (ACCEPTANCE-TESTS.md §10, casos CT-L2-01…07 sobre InMemoryL2Store; PLAN T-3.2). Prueba en rojo: falla por el
// primer TODO("T-3.2") de InMemoryL2Store. Los casos viven aquí, en la clase que extiende L2StoreContract (PLAN-DEFECT-009).
// El nombre del método lleva el ID para RedScan; ktlint no admite ese estilo de nombre, de ahí el @Suppress.
@Suppress("ktlint:standard:function-naming")
class CtL2ImRedTest : L2StoreContract() {
    override fun newStore(): L2Store = InMemoryL2Store()

    @Tag("CT-L2-IM")
    @Tag("RED")
    @Test
    fun CT_L2_IM_contract() {
        runBlocking {
            // CT-L2-01: get devuelve los bytes escritos (incluidos 0x00 y 0xFF); set devuelve true.
            val roundTrip = newStore()
            val payload = byteArrayOf(0x00, 0xFF.toByte(), 0x10)
            assertTrue(roundTrip.set("k", payload, 60_000L, SetMode.ALWAYS))
            assertArrayEquals(payload, roundTrip.get("k"))

            // CT-L2-02: tras el TTL, get devuelve null.
            val expiring = newStore()
            expiring.set("k", byteArrayOf(1), 50L, SetMode.ALWAYS)
            delay(200)
            assertNull(expiring.get("k"))

            // CT-L2-03: IF_ABSENT no sobrescribe.
            val ifAbsent = newStore()
            assertTrue(ifAbsent.set("k", byteArrayOf(1), 60_000L, SetMode.IF_ABSENT))
            assertFalse(ifAbsent.set("k", byteArrayOf(2), 60_000L, SetMode.IF_ABSENT))
            assertArrayEquals(byteArrayOf(1), ifAbsent.get("k"))

            // CT-L2-04: ALWAYS sobrescribe y reinicia el TTL.
            val always = newStore()
            always.set("k", byteArrayOf(1), 200L, SetMode.ALWAYS)
            assertTrue(always.set("k", byteArrayOf(2), 60_000L, SetMode.ALWAYS))
            delay(400)
            assertArrayEquals(byteArrayOf(2), always.get("k"))

            // CT-L2-05: borrar una clave inexistente no falla.
            val idempotent = newStore()
            idempotent.delete("missing")
            idempotent.delete("missing")
            assertNull(idempotent.get("missing"))

            // CT-L2-06: deleteByPrefix elimina solo las del prefijo, con más de SCAN_BATCH_SIZE claves.
            val byPrefix = newStore()
            val matching = SmartCacheDefaults.SCAN_BATCH_SIZE + 10
            repeat(matching) { byPrefix.set("p:$it", byteArrayOf(1), 60_000L, SetMode.ALWAYS) }
            repeat(5) { byPrefix.set("q:$it", byteArrayOf(1), 60_000L, SetMode.ALWAYS) }
            byPrefix.deleteByPrefix("p:")
            for (i in 0 until matching) assertNull(byPrefix.get("p:$i"), "p:$i debía borrarse")
            for (i in 0 until 5) assertNotNull(byPrefix.get("q:$i"), "q:$i no debía borrarse")

            // CT-L2-07: un segundo close() no tiene efecto.
            val closing = newStore()
            closing.close()
            closing.close()
        }
    }
}
