// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.TestConstants
import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.internal.internalOverrides
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// AT-K06 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.3 `get(key, loader)` (`inFlightLoads`, `cacheScope.async`) y §9.4, tiempo
// virtual). Prueba en rojo, de nivel A (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el L2 en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones: hay `TestConstants.TEST_CALLER_COUNT` llamadores tempranos más uno tardío (ACCEPTANCE-TESTS.md: «otra se une a mitad
// de la carga»); el tardío entra a mitad de la carga, con el tiempo avanzado con `harness.advance`. La precondición «se une a la
// carga en vuelo» se comprueba con sus sondas.
@OptIn(InternalSmartCacheApi::class, ExperimentalCoroutinesApi::class)
@Suppress("ktlint:standard:function-naming")
class AtK06SingleFlightRedTest {
    @Tag("AT-K06")
    @Tag("RED")
    @Test
    fun AT_K06_singleFlight_manyConcurrentCallers() =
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

                val earlyCallers = List(TestConstants.TEST_CALLER_COUNT) { async { users.get(KEY, source) } }
                runCurrent()
                assertEquals(1, sourceCalls.get(), "el primer llamador inicia la carga")
                assertEquals(1, manager.internalOverrides.inFlightLoadCount(), "los demás llamadores se unen a la carga en vuelo")

                harness.advance(SOURCE_DELAY / 2)
                val lateCaller = async { users.get(KEY, source) }
                runCurrent()
                assertEquals(1, manager.internalOverrides.inFlightLoadCount(), "el llamador tardío se une a la carga en vuelo")
                assertEquals(1, sourceCalls.get(), "el llamador tardío no inicia una carga nueva")

                harness.advance(SOURCE_DELAY / 2)
                val results = (earlyCallers + lateCaller).awaitAll()
                assertEquals(1, sourceCalls.get(), "la fuente se invoca una sola vez")
                assertEquals(
                    List(TestConstants.TEST_CALLER_COUNT + 1) { SOURCE_VALUE },
                    results,
                    "todos los llamadores (tempranos y tardío) reciben el mismo valor",
                )
                assertEquals(0, manager.internalOverrides.inFlightLoadCount(), "al terminar no queda entrada en single-flight")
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
