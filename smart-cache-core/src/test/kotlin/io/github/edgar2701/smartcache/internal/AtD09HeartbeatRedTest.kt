// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.SeededRandomSource
import io.github.edgar2701.smartcache.VirtualClock
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// AT-D09 (ACCEPTANCE-TESTS.md; PLAN T-4.5, §6.3 «HeartbeatEmitter»). Prueba en rojo: la primera llamada, InMemoryBusHub.newBus,
// falla con TODO("T-3.2") fuera de cualquier aserción. El tiempo de corrutina es virtual (runTest) y el reloj de pared avanza en
// el mismo paso, así que sentAtEpochMillis refleja el tiempo simulado.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class AtD09HeartbeatRedTest {
    @Tag("AT-D09")
    @Tag("RED")
    @Test
    fun AT_D09_heartbeat_isEmittedPerInstance_withJitterAndConsecutiveSequence() =
        runTest {
            // Primera llamada: TODO("T-3.2") del bus, fuera de cualquier aserción.
            val hub = InMemoryBusHub()
            val probe = hub.newBus()
            val received = mutableListOf<WireMessage>()
            probe.start { payload ->
                val decoded = WireCodec.decode(payload)
                assertTrue(decoded is WireDecodeResult.Ok, "latido mal formado: $decoded")
                received += (decoded as WireDecodeResult.Ok).message
            }

            val clock = VirtualClock()
            val emitters =
                (1..3).map { index ->
                    val publisher =
                        InvalidationPublisher(
                            scope = this,
                            bus = hub.newBus(),
                            originId = UUID(0L, index.toLong()),
                            wallClock = clock,
                            monotonicClock = clock,
                        )
                    HeartbeatEmitter(this, publisher, SeededRandomSource(index.toLong()))
                }
            emitters.forEach { it.start() }

            // 60 s virtuales en pasos de 100 ms; el reloj de pared avanza con cada paso.
            repeat(600) {
                advanceTimeBy(100.milliseconds)
                clock.advance(100.milliseconds)
                runCurrent()
            }

            val origins = received.map { it.originId }.toSet()
            assertEquals(3, origins.size, "un emisor por instancia")
            for (origin in origins) {
                val own = received.filter { it.originId == origin }.sortedBy { it.sequence }
                assertTrue(own.size in 10..15, "latidos de $origin: ${own.size}, se esperan entre 10 y 15")
                assertEquals((1L..own.size.toLong()).toList(), own.map { it.sequence }, "sequence consecutiva de $origin")
                val intervals = own.zipWithNext { a, b -> b.sentAtEpochMillis - a.sentAtEpochMillis }
                assertTrue(intervals.all { it in 4_000L..6_000L }, "intervalos de $origin fuera de 5 s ± 20 %: $intervals")
            }

            // Tras close() no se emite nada más.
            val before = received.size
            emitters.forEach { it.close() }
            advanceTimeBy(60.seconds)
            runCurrent()
            assertEquals(before, received.size, "tras close() no hay más latidos")
        }
}
