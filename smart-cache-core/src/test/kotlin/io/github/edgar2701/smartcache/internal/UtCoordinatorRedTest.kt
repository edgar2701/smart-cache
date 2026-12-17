// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.Degraded
import io.github.edgar2701.smartcache.api.DegradedReason
import io.github.edgar2701.smartcache.api.InvalidationReceived
import io.github.edgar2701.smartcache.api.InvalidationType
import io.github.edgar2701.smartcache.api.ManagerHealth
import io.github.edgar2701.smartcache.api.MessageIgnored
import io.github.edgar2701.smartcache.api.MessageIgnoredReason
import io.github.edgar2701.smartcache.api.SequenceGapDetected
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

// UT-COORDINATOR (ACCEPTANCE-TESTS.md; PLAN T-4.6a, §6.3 «Coordinador (un único actor)»). Prueba en rojo: la primera llamada de cada
// bloque, start(), falla con un TODO fuera de cualquier aserción (el harness crea antes el tracker: TODO("T-4.2"), dentro del cierre de T-4.6a; después start(): T-4.6a). Un solo método porque el ID tiene un único @Tag (regla 6); cada
// bloque usa su propio harness y su propio bus.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class UtCoordinatorRedTest {
    @Tag("UT-COORDINATOR")
    @Tag("RED")
    @Test
    fun UT_COORDINATOR_actorStateUnknownCachesGlobalInvalidationsAndLimits() =
        runTest {
            singleActorProcessesConcurrentSendersWithoutLosingUpdates()
            unknownCacheIsIgnoredAfterAdvancingTheSequence()
            firstMessageOfAnOriginIsNotChecked()
            invalidateAllIsPerCacheOrGlobalAndAudited()
            inactiveOriginsArePurged()
            queueOverflowDegradesWithCoordinatorOverflow()
            knownOriginsAreCapped()
        }

    private fun TestScope.fresh() = CoordinatorHarness(backgroundScope, InMemoryBusHub(), 3, 60.seconds)

    private suspend fun TestScope.singleActorProcessesConcurrentSendersWithoutLosingUpdates() {
        val h = fresh()
        h.coordinator.start()
        val threads = 8
        val perThread = 200
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val done = CountDownLatch(threads)
        repeat(threads) { t ->
            pool.execute {
                ready.countDown()
                go.await()
                for (seq in 1..perThread) h.coordinator.onBusMessage(peerBytes(h, seq.toLong(), originOf(t + 1)))
                done.countDown()
            }
        }
        ready.await()
        go.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS), "los emisores terminan")
        pool.shutdown()
        runCurrent()

        assertEquals(
            threads * perThread,
            h.sink.events
                .filterIsInstance<InvalidationReceived>()
                .size,
            "ningún mensaje se pierde",
        )
        assertEquals(0L, h.coordinator.stats.sequenceGaps, "el orden por origen se conserva: sin huecos")
        assertEquals(0L, h.coordinator.stats.messagesIgnored, "y sin duplicados falsos")
    }

    private suspend fun TestScope.unknownCacheIsIgnoredAfterAdvancingTheSequence() {
        val h = fresh()
        h.coordinator.start()
        deliverAndRun(h, peerBytes(h, 1, cacheName = "ghost"))
        assertEquals(
            listOf(MessageIgnored(MessageIgnoredReason.UNKNOWN_CACHE, PEER_ORIGIN)),
            h.sink.events.filterIsInstance<MessageIgnored>(),
        )
        deliverAndRun(h, peerBytes(h, 2))
        assertTrue(h.sink.events.none { it is SequenceGapDetected }, "la sequence avanzó con el mensaje ignorado")
    }

    private suspend fun TestScope.firstMessageOfAnOriginIsNotChecked() {
        val h = fresh()
        h.coordinator.start()
        val origin = originOf(5)
        deliverAndRun(h, peerBytes(h, 9_999_999L, origin)) // por encima de MAX_SEQUENCE_JUMP: es línea base
        assertTrue(h.sink.events.none { it is MessageIgnored || it is SequenceGapDetected })
        assertEquals(
            1,
            h.sink.events
                .filterIsInstance<InvalidationReceived>()
                .count { it.originId == origin },
        )
    }

    private suspend fun TestScope.invalidateAllIsPerCacheOrGlobalAndAudited() {
        val h = fresh()
        h.coordinator.start()
        val ordersTicket = h.tracker.issueTicket("orders", encodedKey(2))
        val billingTicket = h.tracker.issueTicket("billing", encodedKey(2))

        deliverAndRun(h, peerBytes(h, 1, type = "INVALIDATE_ALL", cacheName = "billing"))
        assertEquals(1, h.l1Billing.flushes)
        assertEquals(0, h.l1.flushes, "una caché concreta no vacía las demás")
        assertTrue(h.tracker.isTicketValid(ordersTicket), "el contador es por caché")
        assertFalse(h.tracker.isTicketValid(billingTicket))
        assertEquals("invalidateAll received cache=billing origin=$PEER_ORIGIN", h.logger.infos.last())

        deliverAndRun(h, peerBytes(h, 2, type = "INVALIDATE_ALL", cacheName = "*"))
        assertEquals(1, h.l1.flushes)
        assertEquals(2, h.l1Billing.flushes)
        assertFalse(h.tracker.isTicketValid(ordersTicket), "'*' anula los tickets de todas las cachés")
        assertEquals("invalidateAll received cache=* origin=$PEER_ORIGIN", h.logger.infos.last())
        assertEquals(
            listOf(InvalidationType.INVALIDATE_ALL, InvalidationType.INVALIDATE_ALL),
            h.sink.events
                .filterIsInstance<InvalidationReceived>()
                .map { it.type },
        )
    }

    private suspend fun TestScope.inactiveOriginsArePurged() {
        val h = fresh()
        h.coordinator.start()
        deliverAndRun(h, peerBytes(h, 5))
        advanceBoth(h, 80.seconds) // más de ORIGIN_RETENTION_FACTOR × heartbeatTimeout = 75 s
        deliverAndRun(h, peerBytes(h, 5))
        assertTrue(h.sink.events.none { it is MessageIgnored && it.originId == PEER_ORIGIN }, "el origen purgado se re-basa")
    }

    private suspend fun TestScope.queueOverflowDegradesWithCoordinatorOverflow() {
        val h = fresh()
        h.coordinator.start()
        // El actor no corre hasta runCurrent: COORDINATOR_QUEUE_CAPACITY + 1 envíos seguidos desbordan la cola.
        for (seq in 1..SmartCacheDefaults.COORDINATOR_QUEUE_CAPACITY + 1) h.coordinator.onBusMessage(peerBytes(h, seq.toLong()))
        runCurrent()
        val events = h.sink.events.toList()
        assertTrue(events.contains(Degraded(DegradedReason.COORDINATOR_OVERFLOW)))
        assertTrue(
            events.indexOfFirst {
                it ==
                    Degraded(
                        DegradedReason.COORDINATOR_OVERFLOW,
                    )
            } < events.indexOfFirst { it is InvalidationReceived },
            "la pérdida se declara antes de procesar el siguiente mensaje",
        )
        assertEquals(
            SmartCacheDefaults.COORDINATOR_QUEUE_CAPACITY,
            events.filterIsInstance<InvalidationReceived>().size,
            "el mensaje que no cupo se descarta",
        )
        assertEquals(ManagerHealth.Degraded(DegradedReason.COORDINATOR_OVERFLOW), h.coordinator.health)
    }

    private suspend fun TestScope.knownOriginsAreCapped() {
        val h = fresh()
        h.coordinator.start()
        val total = 100_000
        for (batch in 0 until total / 1_000) {
            for (i in 0 until 1_000) h.coordinator.onBusMessage(peerBytes(h, 1, originOf(batch * 1_000 + i)))
            runCurrent()
        }
        val expectedIgnored = (total - SmartCacheDefaults.MAX_KNOWN_ORIGINS).toLong()
        assertEquals(expectedIgnored, h.coordinator.stats.messagesIgnoredByReason["UNKNOWN_ORIGIN_LIMIT"])
        assertEquals(
            SmartCacheDefaults.MAX_KNOWN_ORIGINS,
            h.sink.events
                .filterIsInstance<InvalidationReceived>()
                .size,
        )
    }
}
