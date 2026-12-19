// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.VirtualClock
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.seconds

// INV-I5 (ACCEPTANCE-TESTS.md; PLAN T-4.4, §6.3 «InvalidationPublisher»). Prueba en rojo: la primera llamada, InMemoryBusHub.newBus,
// falla con TODO("T-3.2") fuera de cualquier aserción. El orden se comprueba en el orden de entrega del bus: si una sequence se publicara
// antes que otra menor, la entrega rompería la secuencia consecutiva. 100 hilos reales pasan a la vez por una barrera.
// El publicador lanza una corrutina permanente: usa un scope propio sobre Dispatchers.Default que se cancela al final. INV-I5 usa hilos
// reales a propósito (barrera de 100 corrutinas, ACCEPTANCE-TESTS.md); es una excepción de §9.4 decidida en PLAN-DEFECT-027 (opción A),
// junto a IT-12: el tiempo real solo se usa como cota superior de espera. Con `this` (el scope de runBlocking), runBlocking esperaría por esa corrutina y la prueba se colgaría.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class InvInI5SingleSenderRedTest {
    @Tag("INV-I5")
    @Tag("RED")
    @Test
    fun INV_I5_singleSenderKeepsSequenceMonotonic() =
        runBlocking {
            // Primera llamada: TODO("T-3.2") del bus, fuera de cualquier aserción.
            val hub = InMemoryBusHub()
            val probe = hub.newBus()
            val delivered = Collections.synchronizedList(mutableListOf<WireMessage>())
            probe.start { payload ->
                val decoded = WireCodec.decode(payload)
                check(decoded is WireDecodeResult.Ok) { "mensaje mal formado: $decoded" }
                delivered += decoded.message
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val clock = VirtualClock()
                val publisher =
                    InvalidationPublisher(
                        scope = scope,
                        bus = hub.newBus(),
                        originId = UUID(0L, 1L),
                        wallClock = clock,
                        monotonicClock = clock,
                    )

                val pool = Executors.newFixedThreadPool(100)
                try {
                    val barrier = CyclicBarrier(100)
                    val tickets =
                        coroutineScope {
                            (1..100)
                                .map { index ->
                                    async(pool.asCoroutineDispatcher()) {
                                        barrier.await()
                                        publisher.enqueue("orders", "1~f1c0", encodedKey(index))
                                    }
                                }.awaitAll()
                        }
                    tickets.forEach { ticket ->
                        assertEquals(PublishResult.Confirmed, ticket.awaitUpTo(5.seconds), "cada solicitud se confirma")
                    }
                } finally {
                    pool.shutdown()
                }

                // Espera a que llegue cada clave (los mensajes pueden agrupar varias claves).
                withTimeout(10.seconds) {
                    while (delivered.sumOf { it.keys.size } < 100) delay(10)
                }
                val sequences = delivered.map { it.sequence }
                assertEquals((1L..sequences.size.toLong()).toList(), sequences, "sequence estrictamente creciente sin saltos")
                assertEquals(100, delivered.sumOf { it.keys.size }, "todas las claves se publican")
            } finally {
                scope.cancel()
            }
        }
}
