// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.testkit.FaultRule
import io.github.edgar2701.smartcache.testkit.FaultyL2Store
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

// AT-D01 (ACCEPTANCE-TESTS.md, dueña T-5.2a; PLAN §6.3 `get(key, loader)` (tras la carga, `writeL2` con `SET`) y `readL2OrMiss`
// (pasarela `L2Gateway`, `L2Error(operation, errorType)`), §6.4 (`get` con FAIL_OPEN), §5.6 (`L2Error`, `l2Errors`). PLAN-DEFECT-029
// (`Fail` sobre toda operación de L2) y PLAN-DEFECT-034, opción A: la lectura emite un `L2Error` con `operation = GET`, y la escritura
// posterior a la carga emite otro con `operation = SET`; `l2Errors` vale 2 tras la lectura).
// Prueba en rojo, de nivel A (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el L2 en memoria (stub de T-3.2) fuera de toda aserción.
// El L2 es un `FaultyL2Store` con `FaultRule.Fail`, que lanza `IOException` en `get`, `set`, `delete` y `deleteByPrefix`.
// La clave es `IdentityStringKeyCodec` (ManagerFixtures.kt), porque la codificación de `KeyCodecs.string()` no está fijada en §5.4.
@Suppress("ktlint:standard:function-naming")
class AtD01FailOpenReadRedTest {
    @Tag("AT-D01")
    @Tag("RED")
    @Test
    fun AT_D01_l2ReadFailure_failOpen_callsLoader() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 (L2 en memoria), fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val faultyL2 = FaultyL2Store(harness.l2Store)
            faultyL2.addRule(FaultRule.Fail(L2_FAILURE_MESSAGE))
            val events = CopyOnWriteArrayList<CacheEvent>()
            val manager =
                harness.newManager(
                    l2 = faultyL2,
                    configure = { addListener(CacheListener { event -> events.add(event) }) },
                )
            try {
                manager.start()
                val users =
                    manager.cache("users", IdentityStringKeyCodec, StringCodec()) {
                        readFailurePolicy(ReadFailurePolicy.FAIL_OPEN)
                    }
                val loads = AtomicInteger()

                val value =
                    users.get(KEY) {
                        loads.incrementAndGet()
                        VALUE
                    }
                assertEquals(VALUE, value, "con FAIL_OPEN la lectura devuelve el valor de la fuente, sin excepción")
                assertEquals(1, loads.get(), "con FAIL_OPEN la fuente se invoca una vez")

                val getErrors = events.filterIsInstance<L2Error>().filter { it.operation == L2Operation.GET }
                assertEquals(1, getErrors.size, "la lectura fallida emite exactamente un L2Error con operation = GET")
                assertEquals(
                    listOf(L2Operation.GET, L2Operation.SET),
                    events.filterIsInstance<L2Error>().map { it.operation },
                    "el primer L2Error es GET (la lectura) y el segundo es SET (la escritura posterior a la carga)",
                )
                assertEquals(
                    2L,
                    users.stats().l2Errors,
                    "tras la lectura, l2Errors vale 2: el GET de la lectura y el SET de la escritura posterior a la carga",
                )
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Clave de la lectura de la prueba. */
        const val KEY: String = "42"

        /** Valor que devuelve el loader. */
        const val VALUE: String = "valor-del-loader"

        /** Mensaje de la falla inyectada en L2. */
        const val L2_FAILURE_MESSAGE: String = "fallo de L2 simulado"
    }
}
