// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.assertThrowsSuspend
import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.internal.internalOverrides
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

// AT-K05 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.3 `loadAndStore` (`withTimeout(loadTimeout)`, `LoaderTimeoutException`) y §9.4,
// tiempo virtual). Prueba en rojo, de nivel A (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el L2 en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones: el tiempo se avanza con `harness.advance`, que mueve a la vez el reloj virtual y el planificador (PLAN §9.4).
// La fuente no termina nunca: `awaitCancellation()` solo acaba cuando vence `loadTimeout`.
@OptIn(InternalSmartCacheApi::class, ExperimentalCoroutinesApi::class)
@Suppress("ktlint:standard:function-naming")
class AtK05LoaderTimeoutRedTest {
    @Tag("AT-K05")
    @Tag("RED")
    @Test
    fun AT_K05_loaderTimeout_throwsLoaderTimeoutException() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del L2 en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val manager = harness.newManager()
            try {
                manager.start()
                val users =
                    manager.cache(CACHE_NAME, IdentityStringKeyCodec, StringCodec()) {
                        loadTimeout(LOAD_TIMEOUT)
                    }
                val neverFinishes: suspend (String) -> String? = { awaitCancellation() }

                val pending = async { users.get(KEY, neverFinishes) }
                runCurrent()
                assertEquals(1, manager.internalOverrides.inFlightLoadCount(), "la carga queda en vuelo antes del vencimiento")

                harness.advance(LOAD_TIMEOUT)
                assertThrowsSuspend<LoaderTimeoutException> { pending.await() }

                assertFalse(manager.internalOverrides.l1Contains(CACHE_NAME, KEY), "un timeout no deja entrada en L1")
                assertNull(harness.l2Store.get(l2KeyOf(CACHE_NAME, KEY)), "un timeout no escribe en L2")
                assertEquals(0, manager.internalOverrides.inFlightLoadCount(), "la carga vencida no deja entrada colgada en single-flight")
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Nombre de la caché de la prueba. */
        const val CACHE_NAME: String = "users"

        /** Clave de la prueba. */
        const val KEY: String = "42"

        /** `loadTimeout` de la caché de la prueba (AT-K05: 2 s). */
        val LOAD_TIMEOUT = 2.seconds
    }
}
