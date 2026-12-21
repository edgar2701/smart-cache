// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.FakeSourceOfTruth
import io.github.edgar2701.smartcache.SourceAction
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

// AT-K01 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §5.5 «Camino feliz de core», §6.3 `get(key, loader)`, §11 T-5.2b). Prueba en rojo,
// de nivel A (source set acceptanceTest). Valores `String` con `StringCodec()`, como el fragmento `snippet` de §5.5 (PLAN-DEFECT-031).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el bus en memoria (stub de T-3.2) fuera de toda aserción.
// Fuente: `FakeSourceOfTruth` con una sola respuesta (sin respuestas sucesivas ni `Delay`, cuya semántica no está fijada).
// El manager corre en el planificador de `runTest`: `ManagerHarness` inyecta `ManagerTestHooks` (PLAN-DEFECT-030).
@Suppress("ktlint:standard:function-naming")
class AtK01HappyPathRedTest {
    @Tag("AT-K01")
    @Tag("RED")
    @Test
    fun AT_K01_happyPath_missThenHit() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 (bus en memoria), fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val manager = harness.newManager()
            try {
                manager.start()
                val users = manager.cache("users", KeyCodecs.string(), StringCodec())
                val source = FakeSourceOfTruth<String, String>()
                source.respond(KEY, SourceAction.Value(VALUE))

                assertEquals(VALUE, users.get(KEY) { source.find(it) }, "la primera lectura devuelve el valor de la fuente")
                assertEquals(VALUE, users.get(KEY) { source.find(it) }, "la segunda lectura devuelve el mismo valor")
                assertEquals(1, source.invocations[KEY], "la fuente se invoca una sola vez: la segunda lectura sirve desde L1")

                val stats = users.stats()
                assertEquals(1L, stats.misses, "la primera lectura cuenta como miss")
                assertEquals(1L, stats.l1Hits, "la segunda lectura cuenta como acierto de L1")
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Clave de la lectura de la prueba. */
        const val KEY: String = "42"

        /** Valor que devuelve la fuente y que ambas lecturas deben devolver. */
        const val VALUE: String = "42"
    }
}
