// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.LoaderTimeoutException
import io.github.edgar2701.smartcache.assertThrowsSuspend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// UT-SINGLEFLIGHT (ACCEPTANCE-TESTS.md; PLAN T-2.3, PLAN-DEFECT-008, PLAN-DEFECT-013). Prueba en rojo: falla por el
// primer TODO("T-2.3") de SingleFlight.join. El scope lo aporta el test: SupervisorJob con dispatcher de runTest.
// Cláusula movida a IT-12 (multi-hilo, T-7.4; PLAN-DEFECT-013): «una carrera perdida cancela el Deferred no iniciado».
// Con un único hilo de prueba la carrera no ocurre, así que no se verifica aquí.
// El nombre del método lleva el ID para RedScan; ktlint no admite ese estilo de nombre, de ahí el @Suppress.
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("ktlint:standard:function-naming")
class UtSingleFlightRedTest {
    @Tag("UT-SINGLEFLIGHT")
    @Tag("RED")
    @Test
    fun UT_SINGLEFLIGHT_coalescesCleansUpAndIsolatesFailures() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            val flight = SingleFlight<String>(scope)

            // Una invocación por clave; el llamador que se une tarde comparte el resultado.
            var calls = 0
            val first =
                async {
                    flight.join("k") {
                        calls++
                        delay(10)
                        "v"
                    }
                }
            val second =
                async {
                    flight.join("k") {
                        calls++
                        "w"
                    }
                }
            assertEquals("v", first.await())
            assertEquals("v", second.await())
            assertEquals(1, calls)

            // Limpieza con remove(key, deferred): completada la carga, la siguiente llamada vuelve a ejecutarla.
            assertEquals("x", flight.join("k") { "x" })

            // Un llamador cancelado no borra la entrada: la carga sigue y otro llamador recibe su resultado.
            calls = 0
            val gate = CompletableDeferred<Unit>()
            val owner =
                launch {
                    flight.join("c") {
                        calls++
                        gate.await()
                        "z"
                    }
                }
            val joiner =
                async {
                    flight.join("c") {
                        calls++
                        "y"
                    }
                }
            runCurrent()
            owner.cancel()
            gate.complete(Unit)
            assertEquals("z", joiner.await())
            assertEquals(1, calls)

            // SupervisorJob: un fallo de carga no cancela el scope.
            assertThrowsSuspend<IllegalStateException> { flight.join("f") { error("boom") } }
            assertTrue(scope.isActive)

            // TimeoutCancellationException se expone como LoaderTimeoutException.
            assertThrowsSuspend<LoaderTimeoutException> {
                flight.join("t") {
                    withTimeout(1.milliseconds) { delay(1.seconds) }
                    "tarde"
                }
            }

            // Ejecución inline (dispatcher no confinado: el bloque corre dentro de la llamada que lo registra): un join anidado con otra
            // clave no provoca «Recursive update».
            val inlineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val inlineFlight = SingleFlight<String>(inlineScope)
            assertEquals("in-out", inlineFlight.join("outer") { inlineFlight.join("inner") { "in" } + "-out" })
            inlineScope.cancel()

            // Un elemento de contexto del llamador no llega al bloque de carga.
            val seen =
                withContext(CoroutineName("caller")) {
                    // currentCoroutineContext() y no coroutineContext: el receptor CoroutineScope de withContext
                    // ocultaría la propiedad importada.
                    flight.join("ctx") { currentCoroutineContext()[CoroutineName]?.name ?: "none" }
                }
            assertEquals("none", seen)

            scope.cancel()
        }
}
