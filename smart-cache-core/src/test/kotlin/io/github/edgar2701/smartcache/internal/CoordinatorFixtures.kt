// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.CacheEvent
import io.github.edgar2701.smartcache.spi.BusListener
import io.github.edgar2701.smartcache.spi.InvalidationBus
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.ContinuationInterceptor
import kotlin.time.Duration

// Dobles y harness compartidos por las pruebas del coordinador (PLAN §6.3, InvalidationCoordinator). El publicador comparte bus
// con el coordinador a través de InMemoryBusHub, así que el latido de arranque vuelve como loopback del propio origen.

internal val PEER_ORIGIN: UUID = UUID(0L, 7L)

/**
 * Contador que da a cada harness su propio origen. `incrementAndGet` desde 100 asigna 101 al primer harness creado en el proceso.
 * El valor depende del orden de creación de los harnesses, no de la prueba; no colisiona con [PEER_ORIGIN] (lsb 7).
 */
private val harnessOrigins = AtomicLong(100L)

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

    override fun estimatedSize(): Long = entries.size.toLong()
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
    /** Origen propio de este harness: distinto por instancia, para que dos harnesses que comparten bus no compartan origen. */
    val originId: UUID = UUID(0L, harnessOrigins.incrementAndGet())
    val clock = SchedulerClock((scope.coroutineContext[ContinuationInterceptor] as TestDispatcher).scheduler)
    val l1 = RecordingLocalCache()
    val l1Billing = RecordingLocalCache()
    val sink = RecordingSink()
    val tracker: InvalidationTracker =
        InvalidationTracker().also {
            it.registerCache("orders")
            it.registerCache("billing")
        }
    val publisher: InvalidationPublisher =
        InvalidationPublisher(scope = scope, bus = hub.newBus(), originId = originId, wallClock = clock, monotonicClock = clock)
    val coordinator: InvalidationCoordinator =
        InvalidationCoordinator(
            scope = scope,
            originId = originId,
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

/** Registro de logger que guarda los mensajes INFO. `SmartCacheLogger` es opt-in desde PLAN-DEFECT-028. */
@OptIn(InternalSmartCacheApi::class)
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

/** Avanza el tiempo virtual; el reloj del harness lo lee del scheduler, así que cada tick ve su propio instante (PLAN §9.4). */
internal fun TestScope.advanceBoth(
    @Suppress("UNUSED_PARAMETER") harness: CoordinatorHarness,
    duration: Duration,
) {
    advanceTimeBy(duration)
    runCurrent()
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

/** Reloj de pared y monótono derivado del scheduler de `runTest` (PLAN §9.4: «los relojes inyectados se derivan de testScheduler»). */
@OptIn(ExperimentalCoroutinesApi::class, InternalSmartCacheApi::class)
internal class SchedulerClock(
    private val scheduler: TestCoroutineScheduler,
    private val baseEpochMillis: Long = 1_700_000_000_000L,
) : MonotonicClock,
    WallClock {
    override fun nowNanos(): Long = scheduler.currentTime * 1_000_000L

    override fun nowEpochMillis(): Long = baseEpochMillis + scheduler.currentTime
}
