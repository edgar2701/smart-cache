// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.Degraded
import io.github.edgar2701.smartcache.api.DegradedReason
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// AT-D15 (ACCEPTANCE-TESTS.md; PLAN T-4.6a, §6.3 «onGapDetected»). Prueba en rojo: la primera llamada, start(), falla con TODO("T-4.6a")
// fuera de cualquier aserción (el harness crea el tracker antes; su TODO es del tracker, T-4.2). gapEpisodeWindow es
// heartbeatInterval × (1 + HEARTBEAT_JITTER_RATIO) = 6 s; gapWindow es 60 s. Desviación: «no se puebla L1» necesita la ruta de lectura
// (T-5.2b) y no se comprueba aquí.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class AtD15GapStormRedTest {
    @Tag("AT-D15")
    @Tag("RED")
    @Test
    fun AT_D15_gapStorm_degradesAfterConfiguredEpisodes() =
        runTest {
            // Tres episodios de hueco separados más de gapEpisodeWindow, dentro de gapWindow: GAP_STORM con gapEpisodesBeforeDegrading = 3.
            val hub = InMemoryBusHub()
            val three = CoordinatorHarness(backgroundScope, hub, gapEpisodesBeforeDegrading = 3, gapWindow = 60.seconds)
            three.coordinator.start()
            deliver(three, peer(three, 1))
            deliver(three, peer(three, 3))
            advance(three, 7.seconds)
            deliver(three, peer(three, 5))
            assertTrue(three.sink.events.none { it is Degraded }, "dos episodios no degradan")
            advance(three, 7.seconds)
            deliver(three, peer(three, 7))
            assertTrue(
                three.sink.events.contains(Degraded(DegradedReason.GAP_STORM)),
                "el tercer episodio degrada con GAP_STORM",
            )
            assertTrue(three.l1.flushes > 0, "cada hueco vacía L1")

            // Episodios fuera de gapWindow no suman: tres huecos separados 61 s no llegan a tres dentro de 60 s.
            val spread = CoordinatorHarness(backgroundScope, hub, gapEpisodesBeforeDegrading = 3, gapWindow = 60.seconds)
            spread.coordinator.start()
            deliver(spread, peer(spread, 1))
            deliver(spread, peer(spread, 3))
            advance(spread, 61.seconds)
            deliver(spread, peer(spread, 5))
            advance(spread, 61.seconds)
            deliver(spread, peer(spread, 7))
            assertTrue(spread.sink.events.none { it is Degraded }, "episodios fuera de ventana no degradan")

            // Con gapEpisodesBeforeDegrading = 1, el primer episodio degrada.
            val one = CoordinatorHarness(backgroundScope, hub, gapEpisodesBeforeDegrading = 1, gapWindow = 60.seconds)
            one.coordinator.start()
            deliver(one, peer(one, 1))
            deliver(one, peer(one, 3))
            assertEquals(
                listOf(Degraded(DegradedReason.GAP_STORM)),
                one.sink.events.filterIsInstance<Degraded>(),
                "un único episodio degrada con gapEpisodesBeforeDegrading = 1",
            )
        }

    private fun TestScope.deliver(
        harness: CoordinatorHarness,
        bytes: ByteArray,
    ) {
        harness.coordinator.onBusMessage(bytes)
        runCurrent()
    }

    private fun TestScope.advance(
        harness: CoordinatorHarness,
        duration: Duration,
    ) {
        harness.clock.advance(duration)
        advanceTimeBy(duration)
        runCurrent()
    }

    private fun peer(
        harness: CoordinatorHarness,
        sequence: Long,
    ): ByteArray = wireBytes("INVALIDATE", PEER_ORIGIN, sequence, harness.clock.nowEpochMillis())
}
