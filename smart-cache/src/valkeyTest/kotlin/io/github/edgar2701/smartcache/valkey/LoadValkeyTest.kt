// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.GlideConnection
import io.github.edgar2701.smartcache.internal.GlideL2Store
import io.github.edgar2701.smartcache.internal.L2StoreException
import io.github.edgar2701.smartcache.internal.RequestLimiter
import io.github.edgar2701.smartcache.internal.SeedCheck
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val READS = 2_000
private const val BURST = 6_000

private typealias Factory = (ValkeyConfig, String, CacheRuntime) -> SmartCaches

private val REMOTE: Factory = SmartCaches.Companion::connectRemote
private val TIERED: Factory = SmartCaches.Companion::connectTiered

/** Task 9.1: many requests at once, against a hung Valkey and against a healthy one. No delete may be lost or fail. */
class LoadValkeyTest {
    private fun prefix(): String = "l-${UUID.randomUUID().toString().take(8)}"

    private fun config(fixture: ValkeyFixture) = fixture.config(requestTimeout = java.time.Duration.ofSeconds(1))

    private fun SmartCaches.texts(value: () -> String): SmartCache<String, String> =
        cache("texts", source = { value() }) { ttl = 5.minutes }

    /** A `write` in the middle of [READS] reads of a hung Valkey ends without error, and L2 loses the old value. */
    private fun writeUnderLoadOfAHungValkey(factory: Factory) {
        StandaloneValkey.start().use { valkey ->
            val prefix = prefix()
            val started = AtomicInteger()
            val logger = LinesLogger()
            val runtime = CacheRuntime(logger = logger, checkpoints = Checkpoints(afterMark = { started.incrementAndGet() }))
            val caches = factory(config(valkey), prefix, runtime)
            var source = "OLD"
            var paused = false
            try {
                val texts = caches.texts { source }
                runBlocking { texts.get("42") }
                assertEquals("OLD", valkey.cli("GET", "$prefix:texts:42"))
                started.set(0)

                valkey.pause()
                paused = true
                runBlocking {
                    val reads = (1..READS).map { async(Dispatchers.Default) { texts.get("read-$it") } }
                    awaitCondition("every read started") { started.get() >= READS }
                    withTimeout(30.seconds) {
                        texts.write("42") { source = "NEW" }
                        reads.awaitAll()
                    }
                }
                valkey.unpause()
                paused = false
                awaitCondition("the instance leaves the outage mode", timeout = 45.seconds) { !caches.isInOutage() }

                assertEquals("", valkey.cli("GET", "$prefix:texts:42"), "the old value is not in Valkey")
                assertEquals("NEW", runBlocking { texts.get("42") })
                assertFalse(logger.lines.any { "Reading from Valkey failed" in it }, "no flood of rejected loads")
            } finally {
                if (paused) valkey.unpause()
                caches.close()
            }
        }
    }

    @Test
    fun `remote - a write in the middle of 2000 reads of a hung Valkey`() = writeUnderLoadOfAHungValkey(REMOTE)

    @Test
    fun `tiered - a write in the middle of 2000 reads of a hung Valkey`() = writeUnderLoadOfAHungValkey(TIERED)

    /** [BURST] `invalidate` at once against a healthy Valkey: none fails and the instance stays in normal mode. */
    private fun burstOfInvalidations(
        valkey: ValkeyFixture,
        factory: Factory,
    ) {
        val logger = LinesLogger()
        // A generous requestTimeout: the point is the limit of requests, not the speed of a loaded machine.
        val caches = factory(valkey.config(), prefix(), CacheRuntime(logger = logger))
        try {
            val texts = caches.texts { "value" }
            val failures =
                runBlocking {
                    (1..BURST)
                        .map { async(Dispatchers.Default) { runCatching { texts.invalidate("k$it") }.exceptionOrNull() } }
                        .awaitAll()
                        .filterNotNull()
                }
            assertEquals(0, failures.size, "first failure: ${failures.firstOrNull()}")
            assertFalse(caches.isInOutage())
            assertEquals(emptyList<String>(), logger.lines.filter { it.startsWith("WARNING") }.take(3))
        } finally {
            caches.close()
        }
    }

    @Test
    fun `remote - a burst of 6000 invalidate on a healthy Valkey`() {
        StandaloneValkey.start().use { burstOfInvalidations(it, REMOTE) }
    }

    @Test
    fun `tiered - a burst of 6000 invalidate on a healthy Valkey`() {
        StandaloneValkey.start().use { burstOfInvalidations(it, TIERED) }
    }

    @Test
    fun `tiered cluster - a burst of 6000 invalidate on a healthy Valkey`() {
        ClusterValkey.start().use { burstOfInvalidations(it, TIERED) }
    }

    @Test
    fun `close ends the operations that wait for their turn`() {
        StandaloneValkey.start().use { valkey ->
            val entered = AtomicInteger()
            val runtime = CacheRuntime(checkpoints = Checkpoints(beforeInvalidate = { entered.incrementAndGet() }))
            val caches = SmartCaches.connectTiered(config(valkey), prefix(), runtime)
            var paused = false
            try {
                val texts = caches.texts { "value" }
                valkey.pause()
                paused = true
                runBlocking {
                    val waiting =
                        (1..BURST).map {
                            async(Dispatchers.Default, CoroutineStart.DEFAULT) { runCatching { texts.invalidate("k$it") } }
                        }
                    awaitCondition("every invalidation started") { entered.get() == BURST }
                    caches.close()
                    // Each one ends, with or without an error; none hangs.
                    withTimeout(20.seconds) { waiting.awaitAll() }
                }
            } finally {
                if (paused) valkey.unpause()
                caches.close()
            }
        }
    }
}

/** Should the limit of requests ever be passed, GLIDE's own rejection must leave a delete pending, not fail it. */
class GlideRejectionTest {
    @Test
    fun `GLIDE's rejection above its limit is read as not sent, never as a refusal of Valkey`() {
        StandaloneValkey.start().use { valkey ->
            val config = valkey.config(requestTimeout = java.time.Duration.ofSeconds(1))
            val over = 50
            val connection =
                GlideConnection(
                    config,
                    receiver = null,
                    seeds = SeedCheck.of(config),
                    initial = GlideL2Store.connectClient(config, GlideL2Store.CONNECT_TIMEOUT, null),
                    // No turns: every request reaches GLIDE at once.
                    limiter = RequestLimiter(RequestLimiter.GLIDE_LIMIT + over),
                )
            val store = GlideL2Store(connection)
            try {
                runBlocking { store.probe() }
                valkey.pause()
                val failures =
                    runBlocking {
                        (1..RequestLimiter.GLIDE_LIMIT + over)
                            .map { async { runCatching { store.delete("k$it") }.exceptionOrNull() as L2StoreException } }
                            .awaitAll()
                    }
                assertEquals(over, failures.count { it.reason == "RequestException" })
                assertTrue(failures.all { it.unavailable }, failures.map { it.reason }.distinct().toString())
            } finally {
                runCatching { valkey.unpause() }
                connection.close()
            }
        }
    }
}
