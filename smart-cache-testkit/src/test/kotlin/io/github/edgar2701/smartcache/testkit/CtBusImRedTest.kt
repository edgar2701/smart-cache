// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.testkit

import io.github.edgar2701.smartcache.BusContract
import io.github.edgar2701.smartcache.spi.BusListener
import io.github.edgar2701.smartcache.spi.InvalidationBus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

// CT-BUS-IM (ACCEPTANCE-TESTS.md §10, casos CT-BUS-01…05 sobre InMemoryBusHub; PLAN T-3.2). Prueba en rojo: falla por el
// primer TODO("T-3.2") de InMemoryBusHub. Los buses de la prueba comparten el concentrador (PLAN-DEFECT-009).
// El nombre del método lleva el ID para RedScan; ktlint no admite ese estilo de nombre, de ahí el @Suppress.
@Suppress("ktlint:standard:function-naming")
class CtBusImRedTest : BusContract() {
    private val hub = InMemoryBusHub()
    private val receiveTimeoutMillis = 5_000L

    override fun newBus(): InvalidationBus = hub.newBus()

    @Tag("CT-BUS-IM")
    @Tag("RED")
    @Test
    fun CT_BUS_IM_contract() {
        runBlocking {
            // CT-BUS-01: publicar llega a todos los suscriptores, incluido el emisor.
            val first = newBus()
            val second = newBus()
            val payload = "hola".toByteArray()
            val receivedByFirst = CompletableDeferred<ByteArray>()
            val receivedBySecond = CompletableDeferred<ByteArray>()
            first.start { receivedByFirst.complete(it) }
            second.start { receivedBySecond.complete(it) }
            first.publish(payload)
            assertArrayEquals(payload, withTimeout(receiveTimeoutMillis) { receivedByFirst.await() })
            assertArrayEquals(payload, withTimeout(receiveTimeoutMillis) { receivedBySecond.await() })

            // CT-BUS-02: los mensajes de un emisor llegan en orden.
            val ordered = newBus()
            val received = Channel<ByteArray>(Channel.UNLIMITED)
            ordered.start { received.trySend(it) }
            repeat(50) { ordered.publish(byteArrayOf(it.toByte())) }
            repeat(50) { expected ->
                val message = withTimeout(receiveTimeoutMillis) { received.receive() }
                assertEquals(expected.toByte(), message[0])
            }

            // CT-BUS-03: start() repetido no duplica entregas.
            val repeated = newBus()
            val deliveries = AtomicInteger(0)
            val listener = BusListener { deliveries.incrementAndGet() }
            repeated.start(listener)
            repeated.start(listener)
            repeated.publish(byteArrayOf(1))
            delay(300)
            assertEquals(1, deliveries.get())

            // CT-BUS-04: tras close() no hay entregas al bus cerrado. Un bus vivo del mismo concentrador sí recibe el
            // mensaje: así el caso no pasa en verde si el concentrador deja de entregar. Sin try/runCatching (PLAN §9.3).
            val closing = newBus()
            val afterClose = AtomicInteger(0)
            closing.start { afterClose.incrementAndGet() }
            val live = newBus()
            val liveReceived = CompletableDeferred<ByteArray>()
            live.start { liveReceived.complete(it) }
            closing.close()
            live.publish(byteArrayOf(1))
            assertArrayEquals(byteArrayOf(1), withTimeout(receiveTimeoutMillis) { liveReceived.await() })
            delay(300)
            assertEquals(0, afterClose.get())

            // CT-BUS-05: una excepción en un listener no corta la suscripción.
            val failing = newBus()
            val delivered = Channel<ByteArray>(Channel.UNLIMITED)
            failing.start { message ->
                if (message[0] == 1.toByte()) throw IllegalStateException("fallo del listener") else delivered.trySend(message)
            }
            failing.publish(byteArrayOf(1))
            failing.publish(byteArrayOf(2))
            val message = withTimeout(receiveTimeoutMillis) { delivered.receive() }
            assertEquals(2.toByte(), message[0])
        }
    }
}
