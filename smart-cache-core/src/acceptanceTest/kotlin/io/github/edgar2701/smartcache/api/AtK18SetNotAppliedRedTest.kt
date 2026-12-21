// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.testkit.FaultRule
import io.github.edgar2701.smartcache.testkit.FaultyL2Store
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

// AT-K18 (ACCEPTANCE-TESTS.md, dueña T-5.2a; PLAN §6.3 `writeL2` (`NOT_APPLIED` ⇒ `PopulateSkipped(NOT_APPLIED)`), §6.4, SPI `L2Store.set`).
// Prueba en rojo, de nivel A (source set acceptanceTest). Primera llamada que falla: `ManagerHarness(this)` (stub de T-3.2, L2 en memoria).
// El L2 es un `FaultyL2Store` con `FaultRule.ReturnNotApplied` (PLAN-DEFECT-004, Anexo A): `set` con `IF_ABSENT` devuelve `false`
// sin escribir, como si otro escritor hubiera ganado. La clave está ausente, así que la escritura de la carga usa `IF_ABSENT`.
// Desviaciones: sin `FakeSourceOfTruth` (stub de T-5.2b); el loader es una lambda con contador. La segunda lectura comprueba que L1
// no se pobló: vuelve a cargar y no hay acierto de L1. La codificación de clave es `IdentityStringKeyCodec` (ManagerFixtures.kt).
@Suppress("ktlint:standard:function-naming")
class AtK18SetNotAppliedRedTest {
    @Tag("AT-K18")
    @Tag("RED")
    @Test
    fun AT_K18_setNotApplied_doesNotPopulateL1() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del L2 en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val faultyL2 = FaultyL2Store(harness.l2Store)
            faultyL2.addRule(FaultRule.ReturnNotApplied)
            val events = CopyOnWriteArrayList<CacheEvent>()
            val manager =
                harness.newManager(
                    l2 = faultyL2,
                    configure = { addListener(CacheListener { event -> events.add(event) }) },
                )
            try {
                manager.start()
                val users = manager.cache("users", IdentityStringKeyCodec, StringCodec())
                val loads = AtomicInteger()
                val loader: suspend (String) -> String? = {
                    loads.incrementAndGet()
                    LOADED_VALUE
                }

                assertEquals(LOADED_VALUE, users.get(MISSING_KEY, loader), "devuelve el valor cargado aunque L2 no lo aplique")
                assertEquals(1, loads.get(), "la primera lectura invoca el loader una vez")
                assertNull(
                    harness.l2Store.get(l2KeyOf("users", MISSING_KEY)),
                    "ReturnNotApplied no escribe: L2 sigue sin la clave",
                )
                assertTrue(
                    events.contains(PopulateSkipped("users", PopulateSkipReason.NOT_APPLIED)),
                    "la escritura no aplicada emite PopulateSkipped(NOT_APPLIED)",
                )

                // L1 no se pobló: la segunda lectura no es un acierto de L1 y vuelve a cargar.
                assertEquals(LOADED_VALUE, users.get(MISSING_KEY, loader), "la segunda lectura devuelve el valor cargado")
                assertEquals(2, loads.get(), "la segunda lectura vuelve a invocar el loader: L1 no se pobló")
                assertEquals(0L, users.stats().l1Hits, "ningún acierto de L1 tras una escritura no aplicada")
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Clave ausente en L2 y en L1 (la escritura de la carga usa `IF_ABSENT`). */
        const val MISSING_KEY: String = "42"

        /** Valor que devuelve el loader de la prueba. */
        const val LOADED_VALUE: String = "cargado"
    }
}
