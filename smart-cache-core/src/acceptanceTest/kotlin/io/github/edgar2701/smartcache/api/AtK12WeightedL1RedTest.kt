// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.internal.internalOverrides
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration.Companion.seconds

// AT-K12 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §5.6 («maximumEntries … excluyente con maximumWeight»; `maximumWeight` +
// `weigher`), §6.3 (`populateIfStillValid`: peso con `weigher`), §11 T-5.2b). Prueba en rojo, de nivel A (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el bus en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones y decisiones:
//   - El error de configuración se afirma como `IllegalArgumentException`: es el tipo que fija AT-C01 para la misma exclusión
//     («`maximumEntries` y `maximumWeight` a la vez» ⇒ `IllegalArgumentException`). El momento se deja abierto: el bloque entero
//     va dentro de `cache(...)`, así que da igual si el error sale del setter o de la validación al construir la configuración.
//   - Las dos partes van en un único método: la regla 6 de check-traceability.sh exige un solo `@Tag` por ID y módulo.
//   - El peso lo fija `weigher` = longitud del valor, y el límite es 100; dos valores de peso 60 no caben a la vez.
//   - El control de sondas: L1 debe tener exactamente una de las dos entradas; si L1 estuviera vacía, la prueba fallaría.
//   - El manager usa el *dispatcher* de `runTest` (PLAN §9.4, PLAN-DEFECT-030); la prueba no depende del orden de ejecución.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class AtK12WeightedL1RedTest {
    @Tag("AT-K12")
    @Tag("RED")
    @Test
    fun AT_K12_weightedL1_keepsExactlyOneOfTwoHeavyEntries() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del bus en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val manager = harness.newManager()
            try {
                manager.start()
                val heavy =
                    manager.cache(CACHE_NAME, IdentityStringKeyCodec, StringCodec()) {
                        maximumWeight(L1_MAXIMUM_WEIGHT, Weigher<String, String> { _, value -> value.length })
                    }

                heavy.get(FIRST_KEY) { HEAVY_VALUE }
                heavy.get(SECOND_KEY) { HEAVY_VALUE }

                val residentKeys = listOf(FIRST_KEY, SECOND_KEY).filter { manager.internalOverrides.l1Contains(CACHE_NAME, it) }
                assertEquals(
                    1,
                    residentKeys.size,
                    "con límite de peso $L1_MAXIMUM_WEIGHT y dos entradas de peso $HEAVY_WEIGHT, exactamente una queda en L1 (quedan: $residentKeys)",
                )
                assertEquals(
                    1L,
                    manager.internalOverrides.l1Size(CACHE_NAME),
                    "el número de entradas de L1 coincide con las que quedan",
                )

                // `maximumEntries` y `maximumWeight` a la vez: error de configuración (AT-C01 fija IllegalArgumentException).
                assertThrows<IllegalArgumentException>("maximumEntries y maximumWeight no se pueden fijar a la vez") {
                    manager.cache(CONFLICT_CACHE_NAME, IdentityStringKeyCodec, StringCodec()) {
                        maximumEntries(CONFLICTING_MAXIMUM_ENTRIES)
                        maximumWeight(L1_MAXIMUM_WEIGHT, Weigher<String, String> { _, value -> value.length })
                    }
                }
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Nombre de la caché con límite de peso. */
        const val CACHE_NAME: String = "heavy"

        /** Nombre de la caché que fija a la vez `maximumEntries` y `maximumWeight` (solo para la comprobación de configuración). */
        const val CONFLICT_CACHE_NAME: String = "conflict"

        /** Primera clave cargada. */
        const val FIRST_KEY: String = "a"

        /** Segunda clave cargada. */
        const val SECOND_KEY: String = "b"

        /** Límite de peso de L1 (`maximumWeight`). */
        const val L1_MAXIMUM_WEIGHT: Long = 100L

        /** Peso de cada valor (la longitud del valor, según el `weigher`). */
        const val HEAVY_WEIGHT: Int = 60

        /** Valor de peso `HEAVY_WEIGHT`. */
        val HEAVY_VALUE: String = "h".repeat(HEAVY_WEIGHT)

        /** Límite de entradas que se combina con `maximumWeight` en la comprobación de configuración. */
        const val CONFLICTING_MAXIMUM_ENTRIES: Long = 10L
    }
}
