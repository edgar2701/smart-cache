// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.Degraded
import io.github.edgar2701.smartcache.api.DegradedReason
import io.github.edgar2701.smartcache.api.SequenceGapDetected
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

// AT-D15 (ACCEPTANCE-TESTS.md; PLAN T-4.6a, §6.3 «onGapDetected»). Prueba en rojo: la primera llamada que falla es
// InvalidationTracker.registerCache, dentro de la construcción del harness (TODO T-4.2), antes de start() y fuera de cualquier
// aserción. gapEpisodeWindow es
// heartbeatInterval × (1 + HEARTBEAT_JITTER_RATIO) = 6 s; gapWindow es 60 s. Desviación: «no se puebla L1» necesita la ruta de lectura
// (T-5.2b) y no se comprueba aquí.
// Desviación 2 (rama `spread`, no registrada en ACCEPTANCE-TESTS.md): la ausencia de GAP_STORM se afirma con
// `== Degraded(GAP_STORM)` y no con `none { is Degraded }`, y se exige `count { SequenceGapDetected } == 3` antes. Motivo: un
// watchdog correcto degrada por SILENCE a heartbeatTimeout + WATCHDOG_PERIOD (~16,25 s, AT-D06) durante los 61 s de espera, y
// ese evento no es GAP_STORM. ACCEPTANCE-TESTS.md no tiene columna ni convención para desviaciones; si el mantenedor quiere
// registrarla en la fila AT-D15, debe decidirlo allí.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class AtD15GapStormRedTest {
    @Tag("AT-D15")
    @Tag("RED")
    @Test
    fun AT_D15_gapStorm_degradesAfterConfiguredEpisodes() =
        runTest {
            // Tres episodios de hueco separados más de gapEpisodeWindow, dentro de gapWindow: GAP_STORM con gapEpisodesBeforeDegrading = 3.
            // Cada harness tiene su propio hub: así los mensajes que publica uno no llegan a los coordinadores de los otros.
            val three = CoordinatorHarness(backgroundScope, InMemoryBusHub(), gapEpisodesBeforeDegrading = 3, gapWindow = 60.seconds)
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
            // Decisión: antes se exige que los tres huecos se detecten (si no, un coordinador que ignore los huecos pasaría) y
            // solo después se afirma la ausencia de GAP_STORM. Esta prueba no emite latidos propios, así que el watchdog puede
            // degradar por SILENCE en heartbeatTimeout + WATCHDOG_PERIOD (AT-D06); eso es correcto y no es lo que AT-D15 mide.
            val spread = CoordinatorHarness(backgroundScope, InMemoryBusHub(), gapEpisodesBeforeDegrading = 3, gapWindow = 60.seconds)
            spread.coordinator.start()
            deliver(spread, peer(spread, 1))
            deliver(spread, peer(spread, 3))
            advance(spread, 61.seconds)
            deliver(spread, peer(spread, 5))
            advance(spread, 61.seconds)
            deliver(spread, peer(spread, 7))
            assertEquals(3, spread.sink.events.count { it is SequenceGapDetected }, "cada hueco emite SequenceGapDetected")
            assertTrue(
                spread.sink.events.none { it == Degraded(DegradedReason.GAP_STORM) },
                "episodios fuera de ventana no degradan por GAP_STORM",
            )

            // Con gapEpisodesBeforeDegrading = 1, el primer episodio degrada.
            val one = CoordinatorHarness(backgroundScope, InMemoryBusHub(), gapEpisodesBeforeDegrading = 1, gapWindow = 60.seconds)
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
        advanceTimeBy(duration)
        runCurrent()
    }

    private fun peer(
        harness: CoordinatorHarness,
        sequence: Long,
    ): ByteArray = wireBytes("INVALIDATE", PEER_ORIGIN, sequence, harness.clock.nowEpochMillis())
}
