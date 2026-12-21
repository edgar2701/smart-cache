// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.assertThrowsSuspend
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

// AT-C02 (ACCEPTANCE-TESTS.md, dueña T-5.1; PLAN §11 T-5.1, INV-I7 y §5.2). Prueba en rojo, de nivel I (source set integrationTest).
// La primera llamada que falla es `ManagerHarness(this)`: construye `InMemoryL2Store` (stub de T-3.2), fuera de toda aserción. Si el
// harness existiera, `newManager` fallaría con stub de T-5.1. El manager se inicia con dos cachés y una carga en vuelo.
// Desviaciones: ninguna respecto a la fila; la carga en vuelo se marca con un contador para comprobar que empezó antes de `close()`.
@Suppress("ktlint:standard:function-naming")
class AtC02CloseIdempotenceRedTest {
    @Tag("AT-C02")
    @Tag("RED")
    @Test
    fun AT_C02_closeIsIdempotent_andOperationsAfterCloseFail() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del L2 en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val l2Closes = AtomicInteger()
            val busCloses = AtomicInteger()
            val manager =
                harness.newManager(
                    l2 = countingL2Store(harness.l2Store, l2Closes),
                    invalidationBus = countingBus(harness.bus, busCloses),
                )
            manager.start()
            val users = manager.cache("users", KeyCodecs.string(), StringCodec())
            manager.cache("orders", KeyCodecs.string(), StringCodec())

            // Carga en vuelo: el loader no termina por sí solo, así que solo `close()` puede terminarla.
            val loaderEntries = AtomicInteger()
            val inFlightLoad =
                backgroundScope.async {
                    users.get("42") { _ ->
                        loaderEntries.incrementAndGet()
                        awaitCancellation()
                    }
                }
            runCurrent()
            assertEquals(1, loaderEntries.get(), "la carga debe estar en vuelo antes de cerrar")

            manager.close()
            assertDoesNotThrow({ manager.close() }, "el 2.º close() no debe lanzar")

            assertThrowsSuspend<CacheClosedException> { inFlightLoad.await() }
            assertThrowsSuspend<CacheClosedException> { users.get("42") }
            assertThrowsSuspend<CacheClosedException> { users.put("43", "valor") }

            assertEquals(0, l2Closes.get(), "el L2Store aportado no se cierra: pertenece al consumidor")
            assertEquals(0, busCloses.get(), "el bus aportado no se cierra: pertenece al consumidor")
        }
}
