// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

// INV-I7 (ACCEPTANCE-TESTS.md, dueña T-5.1; PLAN §6.2 «close() es idempotente y libera solo lo que la librería creó», REQ-024/025).
// Prueba en rojo, de nivel I (integrationTest). La primera llamada que falla es `ManagerHarness(this)` (stub de T-3.2, el L2 en memoria),
// fuera de toda aserción; si el harness existiera, `newManager` fallaría con stub de T-5.1.
// Desviación de la fila: el manager se inicia antes de cerrarse (la fila no lo dice). Se elige porque el cierre de un manager en marcha
// es el caso que el invariante protege; el cierre sin iniciar queda sin prueba propia. El recurso propio es el de `onClose`, que la
// fila llama «propio»; L2 y bus son los aportados y no se cierran.
@Suppress("ktlint:standard:function-naming")
class InvI7CloseOwnershipRedTest {
    @Tag("INV-I7")
    @Tag("RED")
    @Test
    fun INV_I7_closeReleasesOnlyOwnedResources() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del L2 en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val l2Closes = AtomicInteger()
            val busCloses = AtomicInteger()
            val ownedCloses = AtomicInteger()
            val manager =
                harness.newManager(
                    l2 = countingL2Store(harness.l2Store, l2Closes),
                    invalidationBus = countingBus(harness.bus, busCloses),
                ) {
                    onClose(AutoCloseable { ownedCloses.incrementAndGet() })
                }
            manager.start()

            assertDoesNotThrow({ manager.close() }, "el 1.er close() no debe lanzar")
            assertDoesNotThrow({ manager.close() }, "el 2.º close() no debe lanzar")

            assertEquals(1, ownedCloses.get(), "el recurso propio (onClose) se cierra exactamente una vez")
            assertEquals(0, l2Closes.get(), "el L2Store aportado no se cierra")
            assertEquals(0, busCloses.get(), "el bus aportado no se cierra")
        }
}
