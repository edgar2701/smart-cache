// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCaches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * With a real Valkey (§3.2): it stops and starts while one `tiered` instance keeps invalidating different keys at about
 * 1 000 per second, and the instance returns to normal mode while those changes go on.
 */
class OutageSustainedWritesValkeyTest {
    @Test
    fun `the instance returns to normal mode while invalidations of different keys keep arriving`() {
        StandaloneValkey.start().use { valkey ->
            val caches =
                SmartCaches.tiered(
                    valkey.config(requestTimeout = java.time.Duration.ofSeconds(1)),
                    "o-${UUID.randomUUID().toString().take(8)}",
                )
            val writers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val sent = AtomicInteger()
            val failed = AtomicInteger()
            val ended = AtomicInteger()
            try {
                val items =
                    caches.cache<String, String>("items", source = { "v" }) {
                        ttl = 5.minutes
                        localTtl = 1.minutes
                    }
                valkey.stop()
                // Paced by the clock: a late turn sends what is due, so the rate holds.
                val writer =
                    writers.launch {
                        val start = System.nanoTime()
                        while (isActive) {
                            val due = (System.nanoTime() - start) * RATE / 1_000_000_000L
                            while (sent.get() < due) {
                                val key = "k${sent.getAndIncrement()}"
                                writers
                                    .launch { runCatching { items.invalidate(key) }.onFailure { failed.incrementAndGet() } }
                                    .invokeOnCompletion { ended.incrementAndGet() }
                            }
                            delay(2)
                        }
                    }
                awaitCondition("10 s of changes with Valkey stopped") { sent.get() >= 10 * RATE }
                assertTrue(caches.isInOutage())

                valkey.restart()
                val pendingAtReturn = caches.pendingCount()
                val sentAtReturn = sent.get()
                val recovered =
                    runCatching {
                        awaitCondition("the instance leaves the outage mode", timeout = BOUND) { !caches.isInOutage() }
                    }.isSuccess
                assertTrue(
                    recovered,
                    "still in outage mode $BOUND after Valkey is back, with invalidations still arriving: " +
                        "$pendingAtReturn pending keys when it came back, ${caches.pendingCount()} pending now, " +
                        "${sent.get() - sentAtReturn} changes made since",
                )

                val sentAtRecovery = sent.get()
                awaitCondition("3 s more of changes in normal mode") { sent.get() >= sentAtRecovery + 3 * RATE }
                assertTrue(writer.isActive, "the writes were still arriving")
                assertFalse(caches.isInOutage(), "it stays in normal mode under the same writes")

                // Once the producer has ended it launches nothing more, so what it sent is final.
                writer.cancel()
                awaitCondition("the producer stops", timeout = BOUND) { writer.isCompleted }
                val launched = sent.get()
                val allEnded =
                    runCatching {
                        awaitCondition("every invalidation ends", timeout = BOUND) { ended.get() == launched }
                    }.isSuccess
                assertTrue(allEnded, "${launched - ended.get()} of $launched invalidations did not end in $BOUND")
                assertEquals(0, failed.get(), "no invalidate failed")
                assertFalse(caches.isInOutage(), "it is still in normal mode once every invalidation ended")
                assertEquals(0, caches.pendingCount(), "no key is left pending")
            } finally {
                writers.cancel()
                caches.close()
            }
        }
    }

    private companion object {
        const val RATE = 1_000L
        val BOUND = 20.seconds
    }
}
