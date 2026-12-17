// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.VirtualClock
import io.github.edgar2701.smartcache.api.CacheEvent
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.CoroutineScope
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
) {
    val clock = VirtualClock()
    val l1 = RecordingLocalCache()
    val sink = RecordingSink()
    val tracker: InvalidationTracker = InvalidationTracker().also { it.registerCache("orders") }
    val publisher: InvalidationPublisher =
        InvalidationPublisher(scope = scope, bus = hub.newBus(), originId = OWN_ORIGIN, wallClock = clock, monotonicClock = clock)
    val coordinator: InvalidationCoordinator =
        InvalidationCoordinator(
            scope = scope,
            originId = OWN_ORIGIN,
            bus = hub.newBus(),
            wallClock = clock,
            monotonicClock = clock,
            tracker = tracker,
            publisher = publisher,
            localCaches = mapOf("orders" to l1),
            gapEpisodesBeforeDegrading = gapEpisodesBeforeDegrading,
            gapWindow = gapWindow,
            eventSink = sink,
        )
}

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
