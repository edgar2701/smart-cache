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

// AT-K07 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.3 «`newCall` en `cacheScope` (sin contexto del llamador, D-11)» y §9.4, tiempo
// virtual). Prueba en rojo, de nivel A (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el L2 en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones: el segundo llamador se une a la carga antes de cancelar el primero; la unión se comprueba con el contador de
// invocaciones de la fuente y con la sonda de cargas en vuelo. El tiempo se avanza con `harness.advance`.
@OptIn(InternalSmartCacheApi::class, ExperimentalCoroutinesApi::class)
@Suppress("ktlint:standard:function-naming")
class AtK07CallerCancellationRedTest {
    @Tag("AT-K07")
    @Tag("RED")
    @Test
    fun AT_K07_callerCancellation_doesNotCancelSharedLoad() =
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
                assertEquals(1, sourceCalls.get(), "el segundo llamador se une a la carga del primero y no inicia otra")
                assertEquals(1, manager.internalOverrides.inFlightLoadCount(), "las dos llamadas comparten una sola carga en vuelo")

                // El primer llamador se cancela antes de que la fuente termine.
                first.cancelAndJoin()
                assertTrue(first.isCancelled, "el primer llamador queda cancelado")

                harness.advance(SOURCE_DELAY)
                assertEquals(SOURCE_VALUE, second.await(), "el segundo llamador recibe el valor de la carga compartida")
                assertEquals(1, sourceCalls.get(), "la fuente se invocó una sola vez")
                assertTrue(manager.internalOverrides.l1Contains(CACHE_NAME, KEY), "el valor compartido queda en L1")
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
