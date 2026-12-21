// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.assertThrowsSuspend
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.testkit.FaultRule
import io.github.edgar2701.smartcache.testkit.FaultyL2Store
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

// AT-D12 (ACCEPTANCE-TESTS.md, dueña T-5.2a; PLAN §6.4 («get: FAIL_CLOSED lanza L2UnavailableException sin invocar al loader»),
// §6.3 `readL2OrMiss` (la pasarela relanza con FAIL_CLOSED), PLAN-DEFECT-029 (`Fail` sobre `get`)). Prueba en rojo, de nivel A
// (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el bus en memoria (stub de T-3.2) fuera de toda aserción.
// El L2 es un `FaultyL2Store` con `FaultRule.Fail`, que lanza `IOException` en `get` sin efecto (PLAN-DEFECT-029).
// El manager corre en el planificador de `runTest`: `ManagerHarness` inyecta `ManagerTestHooks` (PLAN-DEFECT-030).
@Suppress("ktlint:standard:function-naming")
class AtD12FailClosedRedTest {
    @Tag("AT-D12")
    @Tag("RED")
    @Test
    fun AT_D12_failClosed_readThrows() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 (bus en memoria), fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val faultyL2 = FaultyL2Store(harness.l2Store)
            faultyL2.addRule(FaultRule.Fail(L2_FAILURE_MESSAGE))
            val manager = harness.newManager(l2 = faultyL2)
            try {
                manager.start()
                val users =
                    manager.cache("users", KeyCodecs.string(), StringCodec()) {
                        readFailurePolicy(ReadFailurePolicy.FAIL_CLOSED)
                    }
                val loads = AtomicInteger()

                assertThrowsSuspend<L2UnavailableException> {
                    users.get(KEY) {
                        loads.incrementAndGet()
                        VALUE
                    }
                }
                assertEquals(0, loads.get(), "con FAIL_CLOSED el loader no se invoca")
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Clave de la lectura de la prueba. */
        const val KEY: String = "42"

        /** Valor que devolvería el loader si se invocara. */
        const val VALUE: String = "valor"

        /** Mensaje de la falla inyectada en L2. */
        const val L2_FAILURE_MESSAGE: String = "fallo de L2 simulado"
    }
}
