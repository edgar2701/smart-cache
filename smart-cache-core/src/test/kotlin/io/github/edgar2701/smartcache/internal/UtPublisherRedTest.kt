// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// UT-PUBLISHER (ACCEPTANCE-TESTS.md; PLAN T-4.4, §6.3 «InvalidationPublisher», §9.4). Prueba en rojo: la primera llamada, enqueue, falla
// con TODO("T-4.4") fuera de cualquier aserción. El scope usa el dispatcher del scheduler de runTest y el reloj es SchedulerClock, así que
// todo el tiempo es virtual. awaitUpTo es suspend (PLAN-DEFECT-025). Cubre: publishTimeout y resultados, agrupación por caché y versión,
// latidos sin duplicar, sentAtEpochMillis del reloj de pared, lastAssignedSequence, enqueueAll y clave mayor que MAX_KEY_BYTES.
@OptIn(InternalSmartCacheApi::class, ExperimentalCoroutinesApi::class)
@Suppress("ktlint:standard:function-naming")
class UtPublisherRedTest {
    @Tag("UT-PUBLISHER")
    @Tag("RED")
    @Test
    fun UT_PUBLISHER_timeoutGroupingHeartbeatsSequenceAndTimestamps() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            try {
                // Primera llamada: TODO("T-4.4") del publicador, fuera de cualquier aserción.
                val clock = SchedulerClock(testScheduler)
                val origin = UUID(0L, 1L)

                // publishTimeout: un bus que nunca confirma da NotConfirmed al solicitante, a los 300 ms virtuales.
                val silent =
                    InvalidationPublisher(
                        scope = scope,
                        bus = RecordingBus(CompletableDeferred()),
                        originId = origin,
                        wallClock = clock,
                        monotonicClock = clock,
                        publishTimeout = 300.milliseconds,
                    )
                assertEquals(
                    PublishResult.NotConfirmed,
                    silent.enqueue("a", VERSION_1, encodedKey(1)).awaitUpTo(5.seconds),
                    "sin confirmación dentro de publishTimeout: NotConfirmed",
                )

                // Confirmación y reloj de pared: sentAtEpochMillis es el instante de publicación.
                val openBus = RecordingBus(CompletableDeferred<Unit>().apply { complete(Unit) })
                advanceTimeBy(1_234.milliseconds)
                val open =
                    InvalidationPublisher(
                        scope = scope,
                        bus = openBus,
                        originId = origin,
                        wallClock = clock,
                        monotonicClock = clock,
                        publishTimeout = 5.seconds,
                    )
                assertEquals(
                    PublishResult.Confirmed,
                    open.enqueue("a", VERSION_1, encodedKey(2)).awaitUpTo(5.seconds),
                    "confirmada",
                )
                assertEquals(clock.nowEpochMillis(), openBus.published.single().sentAtEpochMillis, "sentAtEpochMillis del reloj de pared")
                assertEquals(1L, open.lastAssignedSequence(), "lastAssignedSequence tras el primer mensaje")

                // Agrupación, latidos sin duplicar y enqueueAll. El emisor queda bloqueado en el primer mensaje, así que el resto se encola.
                val gate = CompletableDeferred<Unit>()
                val bus = RecordingBus(gate)
                val grouped =
                    InvalidationPublisher(
                        scope = scope,
                        bus = bus,
                        originId = origin,
                        wallClock = clock,
                        monotonicClock = clock,
                        publishTimeout = 10.seconds,
                    )
                val blocker = grouped.enqueue("z", VERSION_1, encodedKey(10))
                val invalidations =
                    listOf(
                        grouped.enqueue("a", VERSION_1, encodedKey(11)),
                        grouped.enqueue("a", VERSION_1, encodedKey(12)),
                        grouped.enqueue("a", VERSION_1, encodedKey(13)),
                        grouped.enqueue("b", VERSION_1, encodedKey(14)),
                        grouped.enqueue("a", VERSION_2, encodedKey(15)),
                        grouped.enqueueAll("a", VERSION_1),
                    )
                grouped.enqueueHeartbeat()
                grouped.enqueueHeartbeat()
                grouped.enqueueHeartbeat()
                gate.complete(Unit)

                (listOf(blocker) + invalidations).forEach { ticket ->
                    assertEquals(PublishResult.Confirmed, ticket.awaitUpTo(10.seconds), "cada solicitud se confirma")
                }
                // Vaciar el planificador publica el latido encolado sin esperar en tiempo real.
                advanceUntilIdle()
                assertTrue(bus.published.any { it.type == "HEARTBEAT" }, "el latido encolado se publica")

                val published = bus.published.toList()
                val heartbeats = published.count { it.type == "HEARTBEAT" }
                assertEquals(1, heartbeats, "los latidos encolados mientras hay uno en cola no se duplican")
                val withKeys = published.filter { it.type == "INVALIDATE" && it.cacheName == "a" && it.schemaVersion == VERSION_1 }
                assertEquals(1, withKeys.size, "las tres claves de (a, v1) van en un solo mensaje")
                assertEquals(3, withKeys.single().keys.size, "agrupación de (a, v1)")
                assertTrue(
                    published.any { it.type == "INVALIDATE_ALL" && it.cacheName == "a" && it.schemaVersion == VERSION_1 },
                    "enqueueAll publica INVALIDATE_ALL de la caché",
                )
                assertEquals(published.size.toLong(), grouped.lastAssignedSequence(), "lastAssignedSequence cuenta los mensajes")

                // Clave mayor que MAX_KEY_BYTES: se rechaza antes de encolar, como put y get.
                assertThrows(IllegalArgumentException::class.java) {
                    grouped.enqueue("a", VERSION_1, "x".repeat(1_025))
                }
            } finally {
                scope.cancel()
            }
        }
}
