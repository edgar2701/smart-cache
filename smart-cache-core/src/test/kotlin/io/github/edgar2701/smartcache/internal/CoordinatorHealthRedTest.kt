// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.ChannelSilenceDetected
import io.github.edgar2701.smartcache.api.Degraded
import io.github.edgar2701.smartcache.api.DegradedReason
import io.github.edgar2701.smartcache.api.L2UnavailableException
import io.github.edgar2701.smartcache.api.ManagerHealth
import io.github.edgar2701.smartcache.api.Recovered
import io.github.edgar2701.smartcache.api.SequenceGapDetected
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// AT-D06, AT-D07, AT-D08 e INV-I4 (ACCEPTANCE-TESTS.md; PLAN T-4.6b, §6.3 «watchdog», «onRecovered» y «Arranque»). Pruebas en rojo: la
// primera llamada, start(), falla con un TODO fuera de cualquier aserción (el harness crea antes el tracker: TODO("T-4.2"); después start(): T-4.6a, de la que depende T-4.6b). WATCHDOG_PERIOD = heartbeatInterval / WATCHDOG_DIVISOR =
// 1,25 s. Desviaciones: AT-D08 usa un bus sin *loopback* (NoLoopbackBus) en lugar de FaultyBus, para no depender de las reglas de T-3.3;
// INV-I4 comprueba isChannelDegraded (lo que consulta populateIfStillValid) y los tickets, porque poblar L1 es de la ruta de lectura (T-5.2b);
// AT-D07 parte de un arranque sin confirmar para que el primer latido propio sea la línea base, y no comprueba recentGapEpisodes por separado.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class CoordinatorHealthRedTest {
    private val watchdogPeriod = SmartCacheDefaults.DEFAULT_HEARTBEAT_INTERVAL / SmartCacheDefaults.WATCHDOG_DIVISOR

    @Tag("AT-D06")
    @Tag("RED")
    @Test
    fun AT_D06_silence_degradesWithinTimeoutPlusWatchdogPeriod() =
        runTest {
            val h = CoordinatorHarness(backgroundScope, InMemoryBusHub(), 3, 60.seconds)
            h.coordinator.start() // lastOwnMessageSeenAt parte del instante de start()
            h.l1.put(encodedKey(7), L1Entry("v", 1), 30.seconds)
            val ticket = h.tracker.issueTicket("orders", encodedKey(2))

            advanceBoth(h, SmartCacheDefaults.DEFAULT_HEARTBEAT_TIMEOUT - 1.milliseconds)
            assertEquals(ManagerHealth.Healthy, h.coordinator.health, "sano a heartbeatTimeout − 1 ms")

            advanceBoth(h, 1.milliseconds + watchdogPeriod) // heartbeatTimeout + WATCHDOG_PERIOD
            assertEquals(ManagerHealth.Degraded(DegradedReason.SILENCE), h.coordinator.health)
            assertTrue(h.sink.events.contains(Degraded(DegradedReason.SILENCE)))
            assertTrue(h.sink.events.any { it is ChannelSilenceDetected })
            assertTrue(h.l1.entries.isEmpty(), "la degradación vacía L1")
            assertFalse(h.tracker.isTicketValid(ticket), "y anula los tickets: mientras tanto no se puebla L1")
        }

    @Tag("AT-D07")
    @Tag("RED")
    @Test
    fun AT_D07_recovery_afterConsecutiveOwnHeartbeats() =
        runTest {
            // Arranque sin confirmar: no hay mensaje propio visto, así que el primero es la línea base (no cuenta).
            val h = CoordinatorHarness(backgroundScope, InMemoryBusHub(), 3, 60.seconds, coordinatorBus = NoLoopbackBus())
            h.coordinator.start()
            assertEquals(ManagerHealth.Degraded(DegradedReason.STARTUP_UNCONFIRMED), h.coordinator.health)
            repeat(6) {
                h.publisher.enqueueHeartbeat()
                runCurrent() // un latido ya encolado no se repite (§6.3): se deja publicar cada uno antes del siguiente
            }
            assertTrue(h.publisher.lastAssignedSequence() >= 6, "el publicador asignó las sequence que se van a entregar")
            deliverAndRun(h, peerBytes(h, 5)) // un origen ajeno conocido, que la recuperación debe re-basar

            deliverAndRun(h, peerBytes(h, 2, h.originId, "HEARTBEAT")) // línea base: no cuenta
            deliverAndRun(h, peerBytes(h, 4, h.originId, "HEARTBEAT")) // hueco propio (3 perdido): reinicia, no cuenta
            deliverAndRun(h, peerBytes(h, 5, h.originId, "HEARTBEAT")) // contiguo: cuenta 1 de RECOVERY_CONSECUTIVE_HEARTBEATS = 2
            assertTrue(h.coordinator.isChannelDegraded, "con RECOVERY_CONSECUTIVE_HEARTBEATS − 1 latidos sigue degradado")
            assertTrue(h.sink.events.none { it == Recovered })

            val flushesBefore = h.l1.flushes
            deliverAndRun(h, peerBytes(h, 6, h.originId, "HEARTBEAT")) // contiguo: cuenta 2
            assertEquals(ManagerHealth.Healthy, h.coordinator.health)
            assertEquals(1, h.sink.events.count { it == Recovered })
            assertEquals(flushesBefore + 1, h.l1.flushes, "la recuperación vacía L1 una vez más")

            // knownOrigins quedó limpio: el origen ajeno se re-basa con su siguiente mensaje, sin hueco.
            deliverAndRun(h, peerBytes(h, 9))
            assertTrue(h.sink.events.none { it is SequenceGapDetected && it.originId == PEER_ORIGIN })
        }

    @Tag("AT-D08")
    @Tag("RED")
    @Test
    fun AT_D08_startupWithoutBus_startsDegraded() =
        runTest {
            // Cada harness tiene su propio hub: lo que publica `soft` no llega al coordinador de `strict`.
            val soft = CoordinatorHarness(backgroundScope, InMemoryBusHub(), 3, 60.seconds, coordinatorBus = NoLoopbackBus())
            soft.coordinator.start() // failOnBusUnavailable = false: espera startTimeout y arranca degradado
            assertEquals(ManagerHealth.Degraded(DegradedReason.STARTUP_UNCONFIRMED), soft.coordinator.health)
            assertTrue(soft.sink.events.contains(Degraded(DegradedReason.STARTUP_UNCONFIRMED)))
            val assigned = soft.publisher.lastAssignedSequence()
            // 30 s con heartbeatInterval = 5 s: entre 4 y 8 reintentos (cota con jitter ±20 % y sin reintentar más rápido).
            advanceBoth(soft, SmartCacheDefaults.DEFAULT_HEARTBEAT_INTERVAL * 6)
            val retries = soft.publisher.lastAssignedSequence() - assigned
            assertTrue(retries in 4..8, "reintenta un latido cada heartbeatInterval; reintentos: $retries")
            assertEquals(
                1,
                soft.sink.events.count { it == Degraded(DegradedReason.STARTUP_UNCONFIRMED) },
                "los reintentos no vuelven a emitir ni a contar la degradación (PLAN-DEFECT-023)",
            )

            val strict =
                CoordinatorHarness(
                    backgroundScope,
                    InMemoryBusHub(),
                    3,
                    60.seconds,
                    coordinatorBus = NoLoopbackBus(),
                    failOnBusUnavailable = true,
                )
            val thrown =
                try {
                    strict.coordinator.start()
                    null
                } catch (e: L2UnavailableException) {
                    e
                }
            assertNotNull(thrown, "failOnBusUnavailable = true lanza")
            assertEquals("invalidation bus unavailable", thrown?.message)
        }

    @Tag("INV-I4")
    @Tag("RED")
    @Test
    fun INV_I4_degradedChannelDoesNotPopulateL1_andRecoveryFlushes() =
        runTest {
            val h = CoordinatorHarness(backgroundScope, InMemoryBusHub(), 3, 60.seconds)
            h.coordinator.start()
            advanceBoth(h, SmartCacheDefaults.DEFAULT_HEARTBEAT_TIMEOUT + watchdogPeriod + 1.milliseconds)
            assertTrue(h.coordinator.isChannelDegraded, "degradado por silencio")
            assertEquals(DegradedReason.SILENCE, h.coordinator.degradedReason)

            // Mientras dure la degradación, isChannelDegraded es true: populateIfStillValid no puebla (T-5.2b lo consume).
            val requested = h.tracker.issueTicket("orders", encodedKey(2))
            h.l1.put(encodedKey(7), L1Entry("v", 1), 30.seconds)
            val flushesBefore = h.l1.flushes

            repeat(SmartCacheDefaults.RECOVERY_CONSECUTIVE_HEARTBEATS) {
                h.publisher.enqueueHeartbeat() // vuelve por el *loopback* como latido propio contiguo
                runCurrent()
            }

            assertFalse(h.coordinator.isChannelDegraded)
            assertEquals(ManagerHealth.Healthy, h.coordinator.health)
            assertEquals(flushesBefore + 1, h.l1.flushes, "al recuperarse se vacía L1 una vez más")
            assertTrue(h.l1.entries.isEmpty())
            assertFalse(h.tracker.isTicketValid(requested), "el ticket pedido durante la degradación queda anulado")
        }
}
