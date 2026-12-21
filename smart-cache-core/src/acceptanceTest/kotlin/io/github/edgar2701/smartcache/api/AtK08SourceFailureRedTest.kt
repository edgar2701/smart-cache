// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.TestConstants
import io.github.edgar2701.smartcache.assertThrowsSuspend
import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.internal.internalOverrides
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

// AT-K08 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.4 «Excepción del loader: se propaga y no se cachea», §5.1 «Lanza excepción»,
// §11 T-5.2b). Prueba en rojo, de nivel A (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el bus en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones: la fuente es un *loader* lambda con contador (ver AT-K03). Las comprobaciones de «0 entradas» usan las sondas
// `internalOverrides.l1Contains` / `l1Size` (Anexo A) y la lectura directa de L2. Tras cada fallo se comprueba que las sondas
// sí detectarían una entrada: al final, una lectura válida deja la clave en L1 y en L2. El manager usa el *dispatcher* de `runTest` (PLAN §9.4, PLAN-DEFECT-030).
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class AtK08SourceFailureRedTest {
    @Tag("AT-K08")
    @Tag("RED")
    @Test
    fun AT_K08_sourceFailure_thenRecovery_isTransparent() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del bus en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val manager = harness.newManager()
            try {
                manager.start()
                val users = manager.cache(CACHE_NAME, IdentityStringKeyCodec, StringCodec())
                val calls = AtomicInteger()
                val source: suspend (String) -> String? = { _ ->
                    if (calls.incrementAndGet() <= TestConstants.TEST_FAILURE_COUNT) {
                        throw IOException(SOURCE_FAILURE_MESSAGE)
                    }
                    RECOVERED_VALUE
                }

                repeat(TestConstants.TEST_FAILURE_COUNT) { attempt ->
                    val failure =
                        assertThrowsSuspend<IOException> { users.get(KEY, source) }
                    assertEquals(
                        SOURCE_FAILURE_MESSAGE,
                        failure.message,
                        "el fallo llega al llamador con su mensaje (intento ${attempt + 1})",
                    )
                    assertFalse(manager.internalOverrides.l1Contains(CACHE_NAME, KEY), "un fallo de la fuente no deja entrada en L1")
                    assertEquals(0L, manager.internalOverrides.l1Size(CACHE_NAME), "un fallo de la fuente no deja entradas en L1")
                    assertNull(harness.l2Store.get(l2KeyOf(CACHE_NAME, KEY)), "un fallo de la fuente no escribe en L2")
                }
                assertEquals(TestConstants.TEST_FAILURE_COUNT, calls.get(), "la fuente se invocó una vez por intento fallido")
                assertEquals(
                    TestConstants.TEST_FAILURE_COUNT.toLong(),
                    users.stats().loadFailures,
                    "cada fallo cuenta como carga fallida",
                )

                // Primera respuesta válida: se devuelve, se escribe en L2 y queda en L1.
                assertEquals(RECOVERED_VALUE, users.get(KEY, source), "la primera respuesta válida llega al llamador")
                assertNotNull(harness.l2Store.get(l2KeyOf(CACHE_NAME, KEY)), "tras la respuesta válida, L2 tiene la clave")
                assertTrue(manager.internalOverrides.l1Contains(CACHE_NAME, KEY), "tras la respuesta válida, L1 tiene la clave")

                // La siguiente lectura sirve desde L1 sin invocar la fuente.
                assertEquals(RECOVERED_VALUE, users.get(KEY), "la siguiente lectura devuelve el valor recuperado")
                assertEquals(1L, users.stats().l1Hits, "la siguiente lectura es un acierto de L1")
                assertEquals(TestConstants.TEST_FAILURE_COUNT + 1, calls.get(), "la fuente no se vuelve a invocar")
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Nombre de la caché de la prueba. */
        const val CACHE_NAME: String = "users"

        /** Clave de la prueba. */
        const val KEY: String = "42"

        /** Mensaje de cada fallo simulado de la fuente. */
        const val SOURCE_FAILURE_MESSAGE: String = "fuente no disponible"

        /** Valor que devuelve la fuente tras los fallos. */
        const val RECOVERED_VALUE: String = "recuperado"
    }
}
