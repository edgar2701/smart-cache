// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.spi.SetMode
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

// AT-K15 (ACCEPTANCE-TESTS.md, dueña T-5.2a; PLAN §6.3 «Lectura get(key) sin loader», §11 T-5.2a). Prueba en rojo, de nivel A
// (source set acceptanceTest). Sin `FakeSourceOfTruth`: su cuerpo es stub de T-5.2b y la prueba no puede depender de él; el loader
// no existe en `get(key)`, así que «ningún loader invocado» se afirma con los contadores de carga de `stats()`.
// Primera llamada que falla: `ManagerHarness(this)`, que construye el L2 en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones: el L2 se siembra con un sobre válido (PLAN §7.2) escrito directamente, porque `put` es de T-5.3 y no está en el
// cierre de `Depende` de T-5.2a. La codificación de clave es `IdentityStringKeyCodec` (ver ManagerFixtures.kt).
@Suppress("ktlint:standard:function-naming")
class AtK15GetWithoutLoaderRedTest {
    @Tag("AT-K15")
    @Tag("RED")
    @Test
    fun AT_K15_getWithoutLoader_readsL1ThenL2_andNeverCallsLoader() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del L2 en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val manager = harness.newManager()
            try {
                manager.start()
                val users = manager.cache("users", IdentityStringKeyCodec, StringCodec())

                // L2 con valor y L1 vacío: sobre válido de formatId OPAQUE, sin compresión, vigente.
                val presentKey = "42"
                val plantedValue = "valor-en-l2"
                val expiresAt = harness.clock.nowEpochMillis() + MANAGER_TEST_L2_TTL_MILLIS
                harness.l2Store.set(
                    l2KeyOf("users", presentKey),
                    envelopeBytes(expiresAt, plantedValue.toByteArray(Charsets.UTF_8)),
                    MANAGER_TEST_L2_TTL_MILLIS,
                    SetMode.ALWAYS,
                )

                assertEquals(plantedValue, users.get(presentKey), "la primera lectura sirve el valor de L2")
                assertEquals(plantedValue, users.get(presentKey), "la segunda lectura sirve el valor de L1")
                val afterHits = users.stats()
                assertEquals(1L, afterHits.l2Hits, "solo la primera lectura consulta L2; la segunda es un acierto de L1")
                assertEquals(1L, afterHits.l1Hits, "la primera lectura puebla L1 y la segunda la sirve")

                // Clave ausente: null, sin carga y sin escritura en L2.
                val absentKey = "7"
                assertNull(users.get(absentKey), "una clave ausente devuelve null")
                val afterMiss = users.stats()
                assertEquals(1L, afterMiss.misses, "la ausencia cuenta como miss")
                assertEquals(0L, afterMiss.loadSuccesses, "ningún loader se ejecuta en get(key)")
                assertEquals(0L, afterMiss.loadNulls, "ningún loader se ejecuta en get(key)")
                assertEquals(0L, afterMiss.loadFailures, "ningún loader se ejecuta en get(key)")
                assertNull(harness.l2Store.get(l2KeyOf("users", absentKey)), "la ausencia no escribe nada en L2")
            } finally {
                manager.close()
            }
        }
}
