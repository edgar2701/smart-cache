// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.SeededRandomSource
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

// AT-D09 (ACCEPTANCE-TESTS.md; PLAN T-4.5, §6.3 «HeartbeatEmitter»). Prueba en rojo: la primera llamada, InMemoryBusHub.newBus,
// falla con TODO("T-3.2") fuera de cualquier aserción. El tiempo es virtual y determinista: los relojes derivan del scheduler de
// runTest (SchedulerClock, PLAN §9.4), así que sentAtEpochMillis refleja el instante simulado exacto con la semilla fija.
// El publicador y los emisores lanzan corrutinas permanentes: usan un scope propio (SupervisorJob + dispatcher del mismo scheduler)
// que se cancela al final, en vez de `this`, para que runTest no falle con UncompletedCoroutinesError.
@OptIn(InternalSmartCacheApi::class, ExperimentalCoroutinesApi::class)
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
            val received = Collections.synchronizedList(mutableListOf<WireMessage>())
            probe.start { payload ->
                val decoded = WireCodec.decode(payload)
                assertTrue(decoded is WireDecodeResult.Ok, "latido mal formado: $decoded")
                received += (decoded as WireDecodeResult.Ok).message
            }

            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            try {
                val clock = SchedulerClock(testScheduler)
                val emitters =
                    (1..3).map { index ->
                        val publisher =
                            InvalidationPublisher(
                                scope = scope,
                                bus = hub.newBus(),
                                originId = UUID(0L, index.toLong()),
                                wallClock = clock,
                                monotonicClock = clock,
                            )
                        HeartbeatEmitter(scope, publisher, SeededRandomSource(index.toLong()))
                    }
                emitters.forEach { it.start() }

                // 60 s virtuales. advanceTimeBy ejecuta cada tarea en su instante, y runCurrent cubre las que caen justo al final.
                advanceTimeBy(60.seconds)
                runCurrent()

                val origins = received.map { it.originId }.toSet()
                assertEquals(3, origins.size, "un emisor por instancia")
                for (origin in origins) {
                    val own = received.filter { it.originId == origin }.sortedBy { it.sequence }
                    assertTrue(own.size in 10..15, "latidos de $origin: ${own.size}, se esperan entre 10 y 15")
                    assertEquals((1L..own.size.toLong()).toList(), own.map { it.sequence }, "sequence consecutiva de $origin")
                    val intervals = own.zipWithNext { a, b -> b.sentAtEpochMillis - a.sentAtEpochMillis }
                    assertTrue(intervals.all { it in 4_000L..6_000L }, "intervalos de $origin fuera de 5 s ± 20 %: $intervals")
                }

                // Tras close() no se emite nada más. Se compara el instante de envío (sentAt), no el de entrega: un latido enviado
                // antes de close() puede entregarse después por agrupación o retardo del publicador.
                val closedAt = clock.nowEpochMillis()
                emitters.forEach { it.close() }
                advanceTimeBy(60.seconds)
                runCurrent()
                val sentAfterClose = received.filter { it.sentAtEpochMillis > closedAt }
                assertTrue(sentAfterClose.isEmpty(), "tras close() no hay latidos enviados después de $closedAt: $sentAfterClose")
            } finally {
                scope.cancel()
            }
        }
}
