// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.DegradedReason
import io.github.edgar2701.smartcache.api.InvalidationReceived
import io.github.edgar2701.smartcache.api.ManagerHealth
import io.github.edgar2701.smartcache.api.MessageIgnored
import io.github.edgar2701.smartcache.api.MessageIgnoredReason
import io.github.edgar2701.smartcache.api.SequenceGapDetected
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// AT-D18, AT-D19 y AT-D19b (ACCEPTANCE-TESTS.md; PLAN T-4.6a, §6.3 «onMessage», comprobaciones de D-37); AT-D17, AT-D22 e INV-I10 (T-4.6b, PLAN-DEFECT-024, por el watchdog y la salud). Pruebas
// en rojo: la primera llamada, start(), falla con un TODO fuera de cualquier aserción (el harness crea antes el tracker: TODO("T-4.2"), dentro del cierre de T-4.6a; después start(): T-4.6a). MESSAGE_MAX_AGE_MILLIS y la retención de
// orígenes se derivan en la prueba (ORIGIN_RETENTION_FACTOR × heartbeatTimeout = 75 s). Desviaciones: INV-I10 parte de
// lastAssignedSequence() = 1 (el latido de arranque), no de 4: con el canal real, encolar más latidos los devolvería al coordinador
// como mensajes propios genuinos; la sequence falsificada 9 sigue superando la última asignada. AT-D22 no comprueba AT-K14 (ruta de lectura).
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class CoordinatorChecksRedTest {
    private val maxAgeMillis: Long =
        SmartCacheDefaults.ORIGIN_RETENTION_FACTOR * SmartCacheDefaults.DEFAULT_HEARTBEAT_TIMEOUT.inWholeMilliseconds

    private fun harness(scope: kotlinx.coroutines.test.TestScope) =
        CoordinatorHarness(scope.backgroundScope, InMemoryBusHub(), 3, 60.seconds)

    private fun CoordinatorHarness.ignored(): List<MessageIgnored> = sink.events.filterIsInstance<MessageIgnored>()

    @Tag("AT-D17")
    @Tag("RED")
    @Test
    fun AT_D17_duplicateMessages_areIgnoredVisibly() =
        runTest {
            val h = harness(this)
            h.coordinator.start()
            deliverAndRun(h, peerBytes(h, 5)) // origen A con lastSequence = 5

            deliverAndRun(h, peerBytes(h, 5))
            deliverAndRun(h, peerBytes(h, 3))
            deliverAndRun(h, peerBytes(h, 1, h.originId, "HEARTBEAT")) // sequence propia ya vista (el latido de arranque)

            val duplicate = MessageIgnoredReason.DUPLICATE
            assertEquals(
                listOf(
                    MessageIgnored(duplicate, PEER_ORIGIN),
                    MessageIgnored(duplicate, PEER_ORIGIN),
                    MessageIgnored(duplicate, h.originId),
                ),
                h.ignored(),
            )
            assertEquals(3L, h.coordinator.stats.messagesIgnoredByReason["DUPLICATE"])
            assertEquals(0, h.l1.flushes, "los duplicados no vacían L1")

            // El duplicado no refresca lastSeenAt de A: a 70 s se repite; la purga ocurre en un tick del watchdog (76,25 s) y a 77 s A ya no está.
            advanceBoth(h, 70.seconds)
            deliverAndRun(h, peerBytes(h, 5))
            advanceBoth(h, 7.seconds)
            deliverAndRun(h, peerBytes(h, 8)) // si A siguiera conocido con lastSequence = 5, esto sería un hueco
            assertTrue(h.sink.events.none { it is SequenceGapDetected && it.originId == PEER_ORIGIN }, "A fue purgado: 8 es línea base")
        }

    @Tag("AT-D18")
    @Tag("RED")
    @Test
    fun AT_D18_staleMessage_isIgnored_andDoesNotAdvanceSequence() =
        runTest {
            val h = harness(this)
            h.coordinator.start()
            deliverAndRun(h, peerBytes(h, 5)) // origen A con lastSequence = 5
            val now = h.clock.nowEpochMillis()

            deliverAndRun(h, peerBytes(h, 6, sentAtEpochMillis = now - maxAgeMillis - 1))
            assertEquals(listOf(MessageIgnored(MessageIgnoredReason.STALE, PEER_ORIGIN)), h.ignored())
            deliverAndRun(h, peerBytes(h, 6, sentAtEpochMillis = now))
            assertEquals(1, h.ignored().size, "el 6 con sentAt actual se aplica: no avanzó la secuencia")
            assertTrue(h.sink.events.none { it is SequenceGapDetected }, "sin hueco")

            // Simétrico: sentAt en el futuro más allá de la edad máxima.
            deliverAndRun(h, peerBytes(h, 7, sentAtEpochMillis = now + maxAgeMillis + 1))
            assertEquals(MessageIgnored(MessageIgnoredReason.STALE, PEER_ORIGIN), h.ignored().last())
            deliverAndRun(h, peerBytes(h, 7, sentAtEpochMillis = now))
            assertEquals(2, h.ignored().size)
            assertEquals(
                3,
                h.sink.events
                    .filterIsInstance<InvalidationReceived>()
                    .count { it.originId == PEER_ORIGIN },
            )
        }

    @Tag("AT-D19")
    @Tag("RED")
    @Test
    fun AT_D19_sequenceJump_beyondMax_isIgnored() =
        runTest {
            val h = harness(this)
            h.coordinator.start()
            deliverAndRun(h, peerBytes(h, 5)) // origen A con lastSequence = 5

            deliverAndRun(h, peerBytes(h, 5 + SmartCacheDefaults.MAX_SEQUENCE_JUMP + 1))
            assertEquals(listOf(MessageIgnored(MessageIgnoredReason.SEQUENCE_JUMP, PEER_ORIGIN)), h.ignored())
            assertTrue(h.sink.events.none { it is SequenceGapDetected }, "un salto ignorado no es un hueco")

            deliverAndRun(h, peerBytes(h, 6))
            assertEquals(1, h.ignored().size, "el 6 se aplica: el salto no avanzó la secuencia")
            assertTrue(h.sink.events.none { it is SequenceGapDetected })
        }

    @Tag("AT-D19b")
    @Tag("RED")
    @Test
    fun AT_D19b_sequenceNearMaxLong_noOverflow() =
        runTest {
            val h = harness(this)
            h.coordinator.start()
            deliverAndRun(h, peerBytes(h, Long.MAX_VALUE - 10)) // origen A con lastSequence = MAX − 10

            deliverAndRun(h, peerBytes(h, Long.MAX_VALUE - 9))
            deliverAndRun(h, peerBytes(h, Long.MAX_VALUE - 8))

            assertTrue(h.ignored().isEmpty(), "ni SEQUENCE_JUMP ni DUPLICATE")
            assertTrue(h.sink.events.none { it is SequenceGapDetected }, "ambos son el siguiente: sin hueco")
            assertEquals(
                3,
                h.sink.events
                    .filterIsInstance<InvalidationReceived>()
                    .count { it.originId == PEER_ORIGIN },
            )
        }

    @Tag("AT-D22")
    @Tag("RED")
    @Test
    fun AT_D22_replayAfterPurge_isAcceptedAsNewAndBounded() =
        runTest {
            val h = harness(this)
            h.coordinator.start()
            deliverAndRun(h, peerBytes(h, 5)) // origen A con lastSequence = 5
            advanceBoth(h, 70.seconds)
            val other = originOf(1)
            deliverAndRun(h, peerBytes(h, 9, other)) // otro origen, activo a los 70 s
            // A lleva 78 s inactivo (> 75 s): purgado; el otro, 8 s. El canal está degradado por silencio desde 15 s.
            advanceBoth(h, 8.seconds)
            assertTrue(h.coordinator.isChannelDegraded, "la purga y el reenvío ocurren con el canal degradado (sin latidos propios)")
            h.l1.put(encodedKey(2), L1Entry("v", 1), 30.seconds)

            deliverAndRun(h, peerBytes(h, 5)) // reenvío de A con sentAt actual

            assertTrue(h.ignored().none { it.originId == PEER_ORIGIN }, "se acepta como nuevo")
            assertEquals(
                2,
                h.sink.events
                    .filterIsInstance<InvalidationReceived>()
                    .count { it.originId == PEER_ORIGIN },
            )
            assertTrue(h.l1.entries.containsKey(encodedKey(2)), "el efecto se limita a las claves del mensaje")
            deliverAndRun(h, peerBytes(h, 9, other))
            assertEquals(
                MessageIgnored(MessageIgnoredReason.DUPLICATE, other),
                h.ignored().last(),
                "el otro origen conserva su lastSequence",
            )
        }

    @Tag("INV-I10")
    @Tag("RED")
    @Test
    fun INV_I10_forgedOwnOriginNeverRefreshesLiveness() =
        runTest {
            val h = harness(this)
            h.coordinator.start()
            val forged = { peerBytes(h, 9, h.originId, "HEARTBEAT") } // sequence 9 > lastAssignedSequence() = 1

            // Un mensaje falsificado cada heartbeatInterval durante heartbeatTimeout + WATCHDOG_PERIOD.
            val interval = SmartCacheDefaults.DEFAULT_HEARTBEAT_INTERVAL
            repeat(3) {
                advanceBoth(h, interval)
                deliverAndRun(h, forged())
            }
            assertEquals(ManagerHealth.Healthy, h.coordinator.health, "a 15 s todavía no ha vencido heartbeatTimeout")
            advanceBoth(h, 1.milliseconds + SmartCacheDefaults.DEFAULT_HEARTBEAT_INTERVAL / SmartCacheDefaults.WATCHDOG_DIVISOR)

            val forgedIgnored = MessageIgnored(MessageIgnoredReason.FORGED_OWN_ORIGIN, h.originId)
            assertEquals(List(3) { forgedIgnored }, h.ignored())
            assertEquals(ManagerHealth.Degraded(DegradedReason.SILENCE), h.coordinator.health)
        }
}
