// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

// AT-K03 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §5.1 «Devuelve null: sin negativeCacheTtl no se cachea», §6.3 `get(key, loader)`,
// §11 T-5.2b). Prueba en rojo, de nivel A (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness()`, que construye el bus en memoria (TODO("T-3.2")) fuera de toda aserción.
// Desviaciones: la fuente es un *loader* lambda con contador, como en AT-K15/AT-K18, y no `FakeSourceOfTruth`: su semántica de
// respuestas sucesivas no está fijada (PLAN-DEFECT-010). Se añade un control (una carga no nula sí se escribe en L2) para que la
// comprobación de «L2 sin clave» no pase en vacío. La caché usa el *dispatcher* por defecto: PLAN-DEFECT-030 explica por qué la
// prueba no puede fijarlo todavía; el resultado no depende del orden de ejecución.
@Suppress("ktlint:standard:function-naming")
class AtK03LoaderNullRedTest {
    @Tag("AT-K03")
    @Tag("RED")
    @Test
    fun AT_K03_loaderNull_isNotCached() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: TODO("T-3.2") del bus en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness()
            val manager = harness.newManager()
            try {
                manager.start()
                val users = manager.cache(CACHE_NAME, IdentityStringKeyCodec, StringCodec())
                val loads = AtomicInteger()
                val nullLoader: suspend (String) -> String? = {
                    loads.incrementAndGet()
                    null
                }

                assertNull(users.get(ABSENT_KEY, nullLoader), "el primer get devuelve null")
                assertNull(users.get(ABSENT_KEY, nullLoader), "el segundo get devuelve null")
                assertEquals(REPEATED_READS, loads.get(), "el loader se invoca en cada lectura: un null no se cachea")
                assertEquals(REPEATED_READS.toLong(), users.stats().loadNulls, "ambas cargas cuentan como carga con null")
                assertNull(harness.l2Store.get(l2KeyOf(CACHE_NAME, ABSENT_KEY)), "un null del loader no escribe nada en L2")

                // Control: una carga no nula sí se escribe en L2 con esa misma clave, así que la comprobación anterior no es vacua.
                assertEquals(PRESENT_VALUE, users.get(PRESENT_KEY) { PRESENT_VALUE }, "el control devuelve el valor cargado")
                assertNotNull(
                    harness.l2Store.get(l2KeyOf(CACHE_NAME, PRESENT_KEY)),
                    "el control confirma que la clave de L2 es la esperada",
                )
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Nombre de la caché de la prueba. */
        const val CACHE_NAME: String = "users"

        /** Clave para la que el loader devuelve `null`. */
        const val ABSENT_KEY: String = "x"

        /** Clave del control: el loader devuelve un valor no nulo. */
        const val PRESENT_KEY: String = "y"

        /** Valor del control. */
        const val PRESENT_VALUE: String = "valor"

        /** Lecturas repetidas de la clave ausente (el enunciado de AT-K03 usa dos). */
        const val REPEATED_READS: Int = 2
    }
}
