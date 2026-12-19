// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.TestConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

// AT-D10 (ACCEPTANCE-TESTS.md; PLAN T-4.4, §6.3 «InvalidationPublisher», §9.4). Prueba en rojo: la primera llamada, enqueue, falla con
// TODO("T-4.4") fuera de cualquier aserción. El scope usa el dispatcher del scheduler de runTest y el reloj es SchedulerClock (tiempo
// virtual); awaitUpTo es suspend (PLAN-DEFECT-025).
// Desviación respecto a la fila: la fila reduce la cola con internalOverrides; el constructor ya recibe queueCapacity (PLAN-DEFECT-017),
// así que se usa ese parámetro. El contador es overflowCount() (PLAN-DEFECT-020).
@OptIn(InternalSmartCacheApi::class, ExperimentalCoroutinesApi::class)
@Suppress("ktlint:standard:function-naming")
class AtD10QueueOverflowRedTest {
    @Tag("AT-D10")
    @Tag("RED")
    @Test
    fun AT_D10_queueOverflow_collapsesIntoPerCacheInvalidateAll() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            try {
                val gate = CompletableDeferred<Unit>()
                val bus = RecordingBus(gate)
                val clock = SchedulerClock(testScheduler)
                val publisher =
                    InvalidationPublisher(
                        scope = scope,
                        bus = bus,
                        originId = UUID(0L, 1L),
                        wallClock = clock,
                        monotonicClock = clock,
                        queueCapacity = 2,
                        publishTimeout = 10.seconds,
                    )

                // Bus bloqueado: el emisor se queda en el primer mensaje y la cola de capacidad 2 se desborda.
                // Dos cachés intercaladas: "a" y "b". Primera llamada: TODO("T-4.4") de enqueue, fuera de cualquier aserción.
                val tickets =
                    (0 until TestConstants.TEST_OPERATION_COUNT).map { index ->
                        publisher.enqueue(if (index % 2 == 0) "a" else "b", VERSION_1, encodedKey(index))
                    }
                gate.complete(Unit)

                val results = tickets.map { it.awaitUpTo(10.seconds) }
                assertTrue(results.any { it == PublishResult.NotConfirmed }, "los solicitantes descartados reciben NotConfirmed")

                // Vaciar el planificador publica los INVALIDATE_ALL pendientes sin esperar en tiempo real.
                advanceUntilIdle()
                assertTrue(bus.published.any { it.type == "INVALIDATE_ALL" }, "tras liberar el bus se publican los INVALIDATE_ALL")
                val collapsed = bus.published.filter { it.type == "INVALIDATE_ALL" }
                assertEquals(setOf("a", "b"), collapsed.map { it.cacheName }.toSet(), "un INVALIDATE_ALL por cada caché desbordada")
                assertEquals(2, collapsed.size, "exactamente dos INVALIDATE_ALL")
                assertTrue(collapsed.none { it.cacheName == "*" }, "ningún INVALIDATE_ALL es de *")
                assertEquals(1L, publisher.overflowCount(), "invalidationPublishOverflows = 1")
            } finally {
                scope.cancel()
            }
        }
}
