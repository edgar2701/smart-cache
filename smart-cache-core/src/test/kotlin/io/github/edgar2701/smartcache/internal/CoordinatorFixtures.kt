// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.VirtualClock
import io.github.edgar2701.smartcache.api.CacheEvent
import io.github.edgar2701.smartcache.spi.BusListener
import io.github.edgar2701.smartcache.spi.InvalidationBus
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import java.util.Collections
import java.util.UUID
import kotlin.time.Duration

// Dobles y harness compartidos por las pruebas del coordinador (PLAN §6.3, InvalidationCoordinator). El publicador comparte bus
// con el coordinador a través de InMemoryBusHub, así que el latido de arranque vuelve como loopback del propio origen.

internal val OWN_ORIGIN: UUID = UUID(0L, 99L)
internal val PEER_ORIGIN: UUID = UUID(0L, 7L)

/** L1 simulada: registra vaciados y entradas. */
@OptIn(InternalSmartCacheApi::class)
internal class RecordingLocalCache : LocalCache {
    val entries: MutableMap<String, L1Entry> = mutableMapOf()
    var flushes: Int = 0
    val invalidated: MutableList<String> = mutableListOf()

    override fun getIfPresent(key: String): L1Entry? = entries[key]

    override fun put(
        key: String,
        entry: L1Entry,
        ttl: Duration,
    ) {
        entries[key] = entry
    }

    override fun invalidate(key: String) {
        invalidated += key
        entries.remove(key)
    }

    override fun invalidateAll() {
        flushes++
        entries.clear()
    }

    override fun cleanUp() = Unit
}

/** Sumidero de eventos que guarda cada evento en orden. */
internal class RecordingSink : CacheEventSink {
    val events: MutableList<CacheEvent> = Collections.synchronizedList(mutableListOf())

    override fun emit(event: CacheEvent) {
        events += event
    }
}

/** Coordinador con su publicador, relojes virtuales, tracker real y L1 simulada para la caché "orders". */
@OptIn(InternalSmartCacheApi::class)
internal class CoordinatorHarness(
    scope: CoroutineScope,
    hub: InMemoryBusHub,
    gapEpisodesBeforeDegrading: Int,
    gapWindow: Duration,
    coordinatorBus: InvalidationBus? = null,
    failOnBusUnavailable: Boolean = false,
    val logger: RecordingLogger = RecordingLogger(),
) {
    val clock = VirtualClock()
    val l1 = RecordingLocalCache()
    val l1Billing = RecordingLocalCache()
    val sink = RecordingSink()
    val tracker: InvalidationTracker =
        InvalidationTracker().also {
            it.registerCache("orders")
            it.registerCache("billing")
        }
    val publisher: InvalidationPublisher =
        InvalidationPublisher(scope = scope, bus = hub.newBus(), originId = OWN_ORIGIN, wallClock = clock, monotonicClock = clock)
    val coordinator: InvalidationCoordinator =
        InvalidationCoordinator(
            scope = scope,
            originId = OWN_ORIGIN,
            bus = coordinatorBus ?: hub.newBus(),
            wallClock = clock,
            monotonicClock = clock,
            tracker = tracker,
            publisher = publisher,
            localCaches = mapOf("orders" to l1, "billing" to l1Billing),
            gapEpisodesBeforeDegrading = gapEpisodesBeforeDegrading,
            gapWindow = gapWindow,
            failOnBusUnavailable = failOnBusUnavailable,
            eventSink = sink,
            logger = logger,
        )
}

/** Registro de logger que guarda los mensajes INFO. */
internal class RecordingLogger : SmartCacheLogger {
    val infos: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override fun info(message: String) {
        infos += message
    }

    override fun warn(message: String) = Unit

    override fun debug(message: String) = Unit
}

/** Bus que acepta la suscripción y las publicaciones pero nunca devuelve nada: no hay *loopback* (AT-D08). */
internal class NoLoopbackBus : InvalidationBus {
    override suspend fun start(listener: BusListener) = Unit

    override suspend fun publish(payload: ByteArray) = Unit

    override fun close() = Unit
}

/** Entrega [bytes] al coordinador y deja correr al actor. */
internal fun TestScope.deliverAndRun(
    harness: CoordinatorHarness,
    bytes: ByteArray,
) {
    harness.coordinator.onBusMessage(bytes)
    runCurrent()
}

/** Avanza el reloj del harness y el tiempo de la prueba juntos, en pasos de WATCHDOG_PERIOD, para que cada tick lea su propio instante. */
internal fun TestScope.advanceBoth(
    harness: CoordinatorHarness,
    duration: Duration,
) {
    val step = SmartCacheDefaults.DEFAULT_HEARTBEAT_INTERVAL / SmartCacheDefaults.WATCHDOG_DIVISOR
    var remaining = duration
    while (remaining > Duration.ZERO) {
        val slice = if (remaining < step) remaining else step
        harness.clock.advance(slice)
        advanceTimeBy(slice)
        runCurrent()
        remaining -= slice
    }
}

/** Mensaje de [origin] con `sentAt` = ahora, salvo que se indique otro; la forma respeta la gramática de §7.3 por tipo. */
internal fun peerBytes(
    harness: CoordinatorHarness,
    sequence: Long,
    origin: java.util.UUID = PEER_ORIGIN,
    type: String = "INVALIDATE",
    sentAtEpochMillis: Long = harness.clock.nowEpochMillis(),
    cacheName: String? = null,
    keys: List<String>? = null,
): ByteArray {
    val global = type == "HEARTBEAT" || (type == "INVALIDATE_ALL" && cacheName == "*")
    return wireBytes(
        type,
        origin,
        sequence,
        sentAtEpochMillis,
        cacheName ?: if (type == "HEARTBEAT") "*" else "orders",
        if (global) "" else VERSION_1,
        keys ?: if (type == "INVALIDATE") listOf(encodedKey(1)) else emptyList(),
    )
}

/** Origen ajeno distinto por índice. */
internal fun originOf(index: Int): java.util.UUID = java.util.UUID(1L, index.toLong())

/** Mensaje de bus codificado con el códec real (§7.3). */
internal fun wireBytes(
    type: String,
    origin: UUID,
    sequence: Long,
    sentAtEpochMillis: Long,
    cacheName: String = "orders",
    version: String = VERSION_1,
    keys: List<String> = listOf(encodedKey(1)),
): ByteArray = WireCodec.encode(WireMessage(type, origin, sequence, sentAtEpochMillis, cacheName, version, keys))
