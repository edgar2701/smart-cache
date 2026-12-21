// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.assertThrowsSuspend
import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.internal.internalOverrides
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

// AT-K04 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.3 `loadAndStore` y `sharedLoad.await()`, §6.4, §11 T-5.2b). Prueba en rojo, de nivel A
// (source set acceptanceTest). Valores `String` con `StringCodec()` (PLAN-DEFECT-031).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el bus en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones: la fuente es un *loader* lambda con contador, como en AT-K03, porque la semántica de respuestas sucesivas de
// `FakeSourceOfTruth` no está fijada (PLAN-DEFECT-010). La excepción se compara por tipo y mensaje.
@Suppress("ktlint:standard:function-naming")
class AtK04LoaderExceptionRedTest {
    @Tag("AT-K04")
    @Tag("RED")
    @Test
    @OptIn(InternalSmartCacheApi::class)
    fun AT_K04_loaderException_propagatesAndIsNotCached() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 (bus en memoria), fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val manager = harness.newManager()
            try {
                manager.start()
                val users = manager.cache("users", KeyCodecs.string(), StringCodec())
                val loads = AtomicInteger()
                val loader: suspend (String) -> String? = {
                    if (loads.incrementAndGet() == 1) throw IOException(BOOM_MESSAGE) else VALUE
                }

                val thrown = assertThrowsSuspend<IOException> { users.get(KEY, loader) }
                assertEquals(BOOM_MESSAGE, thrown.message, "la primera lectura propaga la IOException de la fuente")
                assertEquals(
                    0,
                    manager.internalOverrides.inFlightLoadCount(),
                    "el fallo no deja ninguna carga colgada en single-flight",
                )

                assertEquals(VALUE, users.get(KEY, loader), "la segunda lectura vuelve a cargar y devuelve el valor")
                assertEquals(2, loads.get(), "el fallo no se cachea: la segunda lectura invoca la fuente")
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Clave de las dos lecturas de la prueba. */
        const val KEY: String = "42"

        /** Mensaje de la excepción de la primera carga. */
        const val BOOM_MESSAGE: String = "boom"

        /** Valor que devuelve la segunda carga. */
        const val VALUE: String = "42"
    }
}
