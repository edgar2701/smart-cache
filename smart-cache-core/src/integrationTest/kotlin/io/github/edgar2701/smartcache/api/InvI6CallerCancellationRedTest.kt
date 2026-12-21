// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.internal.internalOverrides
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// INV-I6 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.3, G4 e INV-I6: cancelar a un llamador no cancela la carga compartida ni el
// *scope* de la caché; PLAN-DEFECT-030, opción C: sonda `cacheScopeActive`). Prueba en rojo, de nivel I (source set integrationTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el L2 en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones: las sondas de `internalOverrides` (`cacheScopeActive`, `inFlightLoadCount`) sustituyen a la inspección del árbol de
// corrutinas, que PLAN-DEFECT-030 descarta como interfaz de prueba. El tiempo se avanza con `harness.advance`.
@OptIn(InternalSmartCacheApi::class, ExperimentalCoroutinesApi::class)
@Suppress("ktlint:standard:function-naming")
class InvI6CallerCancellationRedTest {
    @Tag("INV-I6")
    @Tag("RED")
    @Test
    fun INV_I6_callerCancellationDoesNotCancelSharedLoad() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del L2 en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val manager = harness.newManager()
            try {
                manager.start()
                val users = manager.cache(CACHE_NAME, IdentityStringKeyCodec, StringCodec())
                val sourceCalls = AtomicInteger()
                val source: suspend (String) -> String? = { _ ->
                    sourceCalls.incrementAndGet()
                    delay(SOURCE_DELAY)
                    SOURCE_VALUE
                }

                val first = async { users.get(KEY, source) }
                runCurrent()
                val second = async { users.get(KEY, source) }
                runCurrent()
                assertEquals(1, sourceCalls.get(), "el segundo llamador se une a la carga del primero")

                first.cancelAndJoin()
                assertTrue(manager.internalOverrides.cacheScopeActive(CACHE_NAME), "cancelar un llamador no cancela el scope de la caché")
                assertEquals(
                    1,
                    manager.internalOverrides.inFlightLoadCount(),
                    "la carga compartida sigue en vuelo tras cancelar al primero",
                )

                harness.advance(SOURCE_DELAY)
                assertEquals(SOURCE_VALUE, second.await(), "el segundo llamador completa con el valor de la carga compartida")
                assertEquals(1, sourceCalls.get(), "la fuente se invocó una sola vez")
                assertTrue(manager.internalOverrides.cacheScopeActive(CACHE_NAME), "el scope de la caché sigue activo al terminar")
                assertEquals(0, manager.internalOverrides.inFlightLoadCount(), "al terminar no queda carga en vuelo")
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Nombre de la caché de la prueba. */
        const val CACHE_NAME: String = "users"

        /** Clave de la prueba. */
        const val KEY: String = "42"

        /** Valor que devuelve la fuente. */
        const val SOURCE_VALUE: String = "42-valor"

        /** Demora virtual de la fuente (contrato de la prueba). */
        val SOURCE_DELAY: Duration = 4.seconds
    }
}
