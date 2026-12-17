// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.CacheEvent
import io.github.edgar2701.smartcache.api.Degraded
import io.github.edgar2701.smartcache.api.MessageIgnored
import io.github.edgar2701.smartcache.api.MessageIgnoredReason
import io.github.edgar2701.smartcache.api.SequenceGapDetected
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

// AT-D05, AT-D16 e INV-I3 (ACCEPTANCE-TESTS.md; PLAN T-4.6a, §6.3 «onMessage» y «onGapDetected»). Pruebas en rojo: la primera llamada,
// start(), falla con un TODO fuera de cualquier aserción (el harness crea antes el tracker: TODO("T-4.2"), dentro del cierre de T-4.6a; después start(): T-4.6a). Desviación de AT-D05: «la siguiente lectura vuelve a poblar L1»
// necesita la ruta de lectura (T-5.2b); aquí se comprueba con el tracker que un ticket nuevo es válido y que el anterior no lo es.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class CoordinatorGapRedTest {
    @Tag("AT-D05")
    @Tag("RED")
    @Test
    fun AT_D05_isolatedSequenceGap_flushesL1_withoutDegrading() =
        runTest {
            val h = CoordinatorHarness(backgroundScope, InMemoryBusHub(), gapEpisodesBeforeDegrading = 3, gapWindow = 60.seconds)
            h.coordinator.start()
            h.l1.put(encodedKey(7), L1Entry("v", 1), 30.seconds)
            deliverAndRun(h, peerBytes(h, 1))
            val inFlight = h.tracker.issueTicket("orders", encodedKey(2)) // carga en vuelo emitida antes del hueco

            deliverAndRun(h, peerBytes(h, 3)) // hueco aislado: falta la sequence 2

            assertTrue(h.sink.events.contains(SequenceGapDetected(PEER_ORIGIN)), "el hueco se anuncia")
            assertTrue(h.l1.flushes > 0, "el hueco vacía todo L1")
            assertTrue(h.l1.entries.isEmpty(), "L1 queda vacía")
            assertFalse(h.tracker.isTicketValid(inFlight), "la carga en vuelo ya no puede poblar L1")
            assertTrue(h.sink.events.none { it is Degraded }, "un hueco aislado no degrada")
            assertFalse(h.coordinator.isChannelDegraded)
            val after = h.tracker.issueTicket("orders", encodedKey(2))
            assertTrue(h.tracker.isTicketValid(after), "con el canal sano, la siguiente carga puede poblar L1")
        }

    @Tag("AT-D16")
    @Tag("RED")
    @Test
    fun AT_D16_subscriberCut_manyOriginGaps_countAsOneEpisode() =
        runTest {
            val h = CoordinatorHarness(backgroundScope, InMemoryBusHub(), gapEpisodesBeforeDegrading = 3, gapWindow = 60.seconds)
            h.coordinator.start()
            val origins = (1..10).map { originOf(it) }
            origins.forEach { deliverAndRun(h, peerBytes(h, 1, it, "HEARTBEAT")) } // línea base de cada origen
            h.l1.put(encodedKey(7), L1Entry("v", 1), 30.seconds)

            // Corte del suscriptor: se pierde la sequence 2 de cada origen; llega la 3 dentro de gapEpisodeWindow.
            origins.forEach { deliverAndRun(h, peerBytes(h, 3, it, "HEARTBEAT")) }

            assertEquals(origins.map { SequenceGapDetected(it) }, h.sink.events.filterIsInstance<SequenceGapDetected>())
            assertEquals(1L, h.coordinator.stats.gapEpisodes, "los 10 huecos son un solo episodio")
            assertEquals(10L, h.coordinator.stats.sequenceGaps)
            assertTrue(h.sink.events.none { it is Degraded }, "un episodio no degrada con gapEpisodesBeforeDegrading = 3")
            assertTrue(h.l1.entries.isEmpty(), "L1 vaciada")
        }

    @Tag("INV-I3")
    @Tag("RED")
    @Test
    fun INV_I3_sequenceGapForcesL1Flush() =
        runTest {
            val h = CoordinatorHarness(backgroundScope, InMemoryBusHub(), gapEpisodesBeforeDegrading = 3, gapWindow = 60.seconds)
            h.coordinator.start()

            // Secuencia 1, 2, 2, 4: el 2 repetido es un duplicado (no vacía); el salto 2 → 4 es un hueco (vacía).
            deliverAndRun(h, peerBytes(h, 1))
            deliverAndRun(h, peerBytes(h, 2))
            deliverAndRun(h, peerBytes(h, 2))
            assertEquals(0, h.l1.flushes, "ni el avance contiguo ni el duplicado vacían L1")
            assertEquals(listOf(duplicate(PEER_ORIGIN)), h.ignored())
            deliverAndRun(h, peerBytes(h, 4))
            assertEquals(1, h.l1.flushes, "el hueco 2 → 4 vacía L1")

            // Secuencia 1, 3, 2 de otro origen: el hueco 1 → 3 vacía; el 2 llega tarde y es un duplicado.
            val other = originOf(1)
            deliverAndRun(h, peerBytes(h, 1, other))
            deliverAndRun(h, peerBytes(h, 3, other))
            assertEquals(2, h.l1.flushes, "el hueco 1 → 3 vacía L1")
            deliverAndRun(h, peerBytes(h, 2, other))
            assertEquals(2, h.l1.flushes, "un mensaje desordenado no vacía")
            assertEquals(listOf(duplicate(PEER_ORIGIN), duplicate(other)), h.ignored())
        }

    private fun duplicate(origin: java.util.UUID) = MessageIgnored(MessageIgnoredReason.DUPLICATE, origin)

    private fun CoordinatorHarness.ignored(): List<CacheEvent> = sink.events.filterIsInstance<MessageIgnored>()
}
