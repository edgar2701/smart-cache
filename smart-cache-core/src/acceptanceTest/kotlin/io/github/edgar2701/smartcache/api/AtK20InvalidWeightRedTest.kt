// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.internal.internalOverrides
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

// AT-K20 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.3 `populateIfStillValid` (`weight < 0` o excepción ⇒ `PopulateSkipped(INVALID_WEIGHT)`),
// §6.6 (`INVALID_WEIGHT_SENTINEL` = -1), §6.4, §11 T-5.2b). Prueba en rojo, de nivel A (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el bus en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones y decisiones:
//   - El `weigher` devuelve `INVALID_WEIGHT_SENTINEL` para "a" y lanza para "b", como pide la fila. Para cualquier otra clave devuelve
//     un peso válido (1), que solo sirve de control.
//   - Control: tras las dos cargas inválidas, una carga con peso válido sí entra en L1. Así la ausencia de "a" y "b" en L1 no pasa
//     en vacío.
//   - Los eventos se recogen con un `CacheListener` del manager (`addListener`, Anexo A) y se cuentan los de `PopulateSkipped`
//     con motivo `INVALID_WEIGHT` para la caché de la prueba.
//   - El manager usa el *dispatcher* de `runTest` (PLAN §9.4, PLAN-DEFECT-030); la prueba no depende del orden de ejecución.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class AtK20InvalidWeightRedTest {
    @Tag("AT-K20")
    @Tag("RED")
    @Test
    fun AT_K20_invalidWeight_skipsPopulate() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del bus en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val events = CopyOnWriteArrayList<CacheEvent>()
            val manager =
                harness.newManager(
                    configure = { addListener(CacheListener { event -> events.add(event) }) },
                )
            try {
                manager.start()
                val weighted =
                    manager.cache(CACHE_NAME, IdentityStringKeyCodec, StringCodec()) {
                        maximumWeight(L1_MAXIMUM_WEIGHT, Weigher<String, String> { key, _ -> weighOf(key) })
                    }

                assertEquals(
                    LOADED_VALUE,
                    weighted.get(NEGATIVE_WEIGHT_KEY) { LOADED_VALUE },
                    "la carga con peso negativo devuelve el valor",
                )
                assertEquals(
                    LOADED_VALUE,
                    weighted.get(THROWING_WEIGHT_KEY) { LOADED_VALUE },
                    "la carga con weigher que lanza devuelve el valor",
                )

                val l1 = manager.internalOverrides
                assertFalse(l1.l1Contains(CACHE_NAME, NEGATIVE_WEIGHT_KEY), "un peso negativo no deja entrada en L1")
                assertFalse(l1.l1Contains(CACHE_NAME, THROWING_WEIGHT_KEY), "un weigher que lanza no deja entrada en L1")
                assertEquals(0L, l1.l1Size(CACHE_NAME), "ninguna de las dos cargas entra en L1")
                assertEquals(
                    EXPECTED_SKIPS,
                    events.count { it == PopulateSkipped(CACHE_NAME, PopulateSkipReason.INVALID_WEIGHT) },
                    "cada carga con peso inválido emite PopulateSkipped(INVALID_WEIGHT)",
                )

                // Control: una carga con peso válido sí entra en L1, así que las comprobaciones de arriba no son vacuas.
                assertEquals(LOADED_VALUE, weighted.get(VALID_WEIGHT_KEY) { LOADED_VALUE }, "la carga con peso válido devuelve el valor")
                assertTrue(l1.l1Contains(CACHE_NAME, VALID_WEIGHT_KEY), "una carga con peso válido sí entra en L1")
            } finally {
                manager.close()
            }
        }

    /** Peso de la prueba: -1 para `NEGATIVE_WEIGHT_KEY`, excepción para `THROWING_WEIGHT_KEY` y 1 en el resto. */
    private fun weighOf(key: String): Int =
        when (key) {
            NEGATIVE_WEIGHT_KEY -> SmartCacheDefaults.INVALID_WEIGHT_SENTINEL
            THROWING_WEIGHT_KEY -> throw IllegalStateException(WEIGHER_FAILURE_MESSAGE)
            else -> VALID_WEIGHT
        }

    private companion object {
        /** Nombre de la caché de la prueba. */
        const val CACHE_NAME: String = "weighted"

        /** Clave cuyo `weigher` devuelve `INVALID_WEIGHT_SENTINEL` (-1). */
        const val NEGATIVE_WEIGHT_KEY: String = "a"

        /** Clave cuyo `weigher` lanza. */
        const val THROWING_WEIGHT_KEY: String = "b"

        /** Clave del control, con peso válido. */
        const val VALID_WEIGHT_KEY: String = "c"

        /** Límite de peso de L1 (`maximumWeight`). */
        const val L1_MAXIMUM_WEIGHT: Long = 100L

        /** Peso válido de las claves que no son de la prueba inválida. */
        const val VALID_WEIGHT: Int = 1

        /** Valor que devuelve el loader en cada carga. */
        const val LOADED_VALUE: String = "cargado"

        /** Número de cargas con peso inválido que deben emitir `PopulateSkipped(INVALID_WEIGHT)`. */
        const val EXPECTED_SKIPS: Int = 2

        /** Mensaje de la excepción que lanza el `weigher` de la clave `THROWING_WEIGHT_KEY`. */
        const val WEIGHER_FAILURE_MESSAGE: String = "weigher fallido"
    }
}
