// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.CacheOptions
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.GlideConnection
import io.github.edgar2701.smartcache.internal.GlideInvalidationBus
import io.github.edgar2701.smartcache.internal.GlideL2Store
import io.github.edgar2701.smartcache.internal.L2StoreException
import io.github.edgar2701.smartcache.internal.OutageGate
import io.github.edgar2701.smartcache.internal.RequestLimiter
import io.github.edgar2701.smartcache.internal.SeedCheck
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

private const val READS = 2_000
private const val BURST = 6_000
private const val CANCELLED = 1_000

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

    private fun keysIn(valkey: ValkeyFixture): Int = valkey.cli("DBSIZE").toInt()

    /** A Valkey that answers, late: it holds every command for [millis] while the client keeps sending. */
    private fun hold(
        valkey: ValkeyFixture,
        millis: Int,
    ) {
        valkey.cli("CLIENT", "PAUSE", "$millis", "ALL")
    }

    private fun patientConfig(valkey: ValkeyFixture) = valkey.config(requestTimeout = java.time.Duration.ofSeconds(20))

    /** Cancelling a caller whose order waits for its turn does not lose the order: `DEL` and `SET` are sent. */
    private fun cancelledOrdersAreSent(factory: Factory) {
        StandaloneValkey.start().use { valkey ->
            val caches = factory(patientConfig(valkey), prefix(), CacheRuntime())
            try {
                val texts = caches.texts { "value" }
                val keys = (1..CANCELLED).map { "k$it" }

                fun cancelAll(order: suspend (String) -> Unit) {
                    hold(valkey, 3_000)
                    runBlocking {
                        keys.map { async(Dispatchers.Default) { withTimeoutOrNull(500.milliseconds) { order(it) } } }.awaitAll()
                    }
                }
                cancelAll { texts.put(it, "stored") }
                awaitCondition("every cancelled put reaches Valkey") { keysIn(valkey) == CANCELLED }

                cancelAll { texts.invalidate(it) }
                awaitCondition("every cancelled invalidate reaches Valkey") { keysIn(valkey) == 0 }
                assertFalse(caches.isInOutage())
            } finally {
                caches.close()
            }
        }
    }

    @Test
    fun `remote - a cancelled put or invalidate that waits for its turn is still sent`() = cancelledOrdersAreSent(REMOTE)

    @Test
    fun `tiered - a cancelled put or invalidate that waits for its turn is still sent`() = cancelledOrdersAreSent(TIERED)

    @Test
    fun `cancelling the futures of Java does not lose the invalidations`() {
        StandaloneValkey.start().use { valkey ->
            val entered = AtomicInteger()
            val runtime = CacheRuntime(checkpoints = Checkpoints(beforeInvalidate = { entered.incrementAndGet() }))
            val caches = SmartCaches.connectTiered(patientConfig(valkey), prefix(), runtime)
            try {
                val texts =
                    caches.asAsync().cache(
                        "texts",
                        String::class.java,
                        String::class.java,
                        { CompletableFuture.completedFuture("value") },
                        CacheOptions.ttl(java.time.Duration.ofMinutes(5)),
                    )
                CompletableFuture.allOf(*(1..CANCELLED).map { texts.put("k$it", "stored") }.toTypedArray()).get(30, TimeUnit.SECONDS)
                hold(valkey, 3_000)
                val futures = (1..CANCELLED).map { texts.invalidate("k$it") }
                awaitCondition("every invalidation started") { entered.get() == CANCELLED }
                futures.forEach { it.cancel(true) }
                awaitCondition("every cancelled invalidation reaches Valkey") { keysIn(valkey) == 0 }
            } finally {
                caches.close()
            }
        }
    }

    /** A source that blocks the threads of its dispatcher does not stop the requests of other callers. */
    @Test
    fun `an invalidate does not wait for requests whose callers cannot run`() {
        StandaloneValkey.start().use { valkey ->
            val started = AtomicInteger()
            val release = CountDownLatch(1)
            val runtime = CacheRuntime(checkpoints = Checkpoints(afterMark = { started.incrementAndGet() }))
            val caches = SmartCaches.connectRemote(patientConfig(valkey), prefix(), runtime)
            try {
                val texts =
                    caches.cache<String, String>("texts", source = { release.await().let { "value" } }) { ttl = 5.minutes }
                hold(valkey, 2_000)
                runBlocking {
                    val reads = (1..READS).map { async(Dispatchers.Default) { texts.get("read-$it") } }
                    awaitCondition("every read started") { started.get() >= READS }
                    val invalidation = Thread { runBlocking { texts.invalidate("42") } }.apply { isDaemon = true }
                    invalidation.start()
                    invalidation.join(15_000)
                    val waiting = invalidation.isAlive
                    release.countDown()
                    reads.awaitAll()
                    assertFalse(waiting, "the invalidate waited for the blocked dispatcher")
                }
            } finally {
                release.countDown()
                caches.close()
            }
        }
    }

    /** `close()` sends what waits: with a healthy Valkey no invalidation that ended without error is lost. */
    private fun closeSendsWhatWaits(tiered: Boolean) {
        StandaloneValkey.start().use { valkey ->
            val prefix = prefix()
            val entered = AtomicInteger()
            val logger = LinesLogger()
            val runtime = CacheRuntime(logger = logger, checkpoints = Checkpoints(beforeInvalidate = { entered.incrementAndGet() }))
            val factory = if (tiered) TIERED else REMOTE
            val caches = factory(valkey.config(), prefix, runtime)
            // Another instance, with every key in memory: it must hear of every one.
            val other = if (tiered) SmartCaches.tiered(valkey.config(), prefix) else null
            try {
                val texts = caches.texts { "value" }
                val onOther = other?.texts { "value" }
                runBlocking {
                    (1..BURST).map { async(Dispatchers.Default) { texts.put("k$it", "stored") } }.awaitAll()
                    onOther?.let { cache -> (1..BURST).map { async(Dispatchers.Default) { cache.get("k$it") } }.awaitAll() }
                }
                assertEquals(BURST, keysIn(valkey))
                runBlocking {
                    val all = (1..BURST).map { async(Dispatchers.Default) { texts.invalidate("k$it") } }
                    awaitCondition("every invalidation started") { entered.get() == BURST }
                    caches.close()
                    all.awaitAll()
                }
                assertEquals(0, keysIn(valkey), "no stale key stays in Valkey")
                other?.let { awaitCondition("every notice arrived") { it.localEntryCount("texts") == 0L } }
                assertEquals(emptyList<String>(), logger.lines.filter { it.startsWith("WARNING") }.take(3))
            } finally {
                caches.close()
                other?.close()
            }
        }
    }

    @Test
    fun `remote - close sends the invalidations that wait, and none is lost`() = closeSendsWhatWaits(tiered = false)

    @Test
    fun `tiered - close sends the invalidations that wait and their notices`() = closeSendsWhatWaits(tiered = true)

    @Test
    fun `close on the only thread of the callers still sends their notices`() {
        StandaloneValkey.start().use { valkey ->
            val prefix = prefix()
            val logger = LinesLogger()
            val caches = SmartCaches.connectTiered(patientConfig(valkey), prefix, CacheRuntime(logger = logger))
            val other = SmartCaches.connectTiered(config(valkey), prefix, CacheRuntime())
            try {
                val texts = caches.texts { "value" }
                val seen = other.texts { "old" }
                runBlocking {
                    assertEquals("old", seen.get("k"))
                    valkey.cli("CLIENT", "PAUSE", "1000", "ALL")
                    // One thread, this one: what follows the DEL cannot run here while close() blocks it.
                    val invalidation = async(start = CoroutineStart.UNDISPATCHED) { texts.invalidate("k") }
                    val started = System.nanoTime()
                    caches.close()
                    val elapsed = (System.nanoTime() - started).nanoseconds
                    assertTrue(elapsed < 4.seconds, "close took $elapsed")
                    invalidation.await()
                }
                awaitCondition("the other instance heard of the invalidation") { other.localEntryCount("texts") == 0L }
                assertEquals(emptyList<String>(), logger.lines.filter { it.startsWith("WARNING") })
            } finally {
                caches.close()
                other.close()
            }
        }
    }

    private val tenKeys = (1..10).map { "k$it" }

    private suspend fun SmartCache<String, String>.writeTenKeys(block: suspend () -> Unit) {
        write(tenKeys.first(), *tenKeys.drop(1).toTypedArray()) { block() }
    }

    @Test
    fun `close on the only thread of a write of ten keys deletes them all`() {
        StandaloneValkey.start().use { valkey ->
            val logger = LinesLogger()
            val caches = SmartCaches.connectRemote(patientConfig(valkey), prefix(), CacheRuntime(logger = logger))
            try {
                val texts = caches.texts { "value" }
                runBlocking {
                    tenKeys.forEach { texts.put(it, "OLD") }
                    valkey.cli("CLIENT", "PAUSE", "300", "WRITE")
                    val write = async(start = CoroutineStart.UNDISPATCHED) { texts.writeTenKeys {} }
                    caches.close()
                    write.await()
                }
                assertEquals(0, keysIn(valkey), "no stale key stays in Valkey")
                assertEquals(emptyList<String>(), logger.lines.filter { it.startsWith("WARNING") })
            } finally {
                caches.close()
            }
        }
    }

    @Test
    fun `close that runs out of time counts every key of a write`() {
        StandaloneValkey.start().use { valkey ->
            val logger = LinesLogger()
            val entered = AtomicInteger()
            val checkpoints = Checkpoints(beforeInvalidate = { entered.incrementAndGet() })
            val runtime = CacheRuntime(logger = logger, checkpoints = checkpoints, closeWait = 500.milliseconds)
            val caches = SmartCaches.connectRemote(patientConfig(valkey), prefix(), runtime)
            try {
                val texts = caches.texts { "value" }
                runBlocking {
                    valkey.cli("CLIENT", "PAUSE", "4000", "WRITE")
                    val write = async(Dispatchers.Default) { runCatching { texts.writeTenKeys {} } }
                    awaitCondition("the invalidation started") { entered.get() > 0 }
                    caches.close()
                    withTimeout(20.seconds) { write.await() }
                }
                val warnings = logger.lines.filter { it.startsWith("WARNING") }
                assertEquals(1, warnings.size, warnings.toString())
                assertTrue("10 changed keys" in warnings.single(), warnings.single())
            } finally {
                caches.close()
            }
        }
    }

    @Test
    fun `a write whose block ends after close warns once that its keys were not sent`() {
        StandaloneValkey.start().use { valkey ->
            val logger = LinesLogger()
            val caches = SmartCaches.connectRemote(config(valkey), prefix(), CacheRuntime(logger = logger))
            try {
                val texts = caches.texts { "value" }
                runBlocking { texts.writeTenKeys { caches.close() } }
                val warnings = logger.lines.filter { it.startsWith("WARNING") }
                assertEquals(1, warnings.size, warnings.toString())
                assertTrue("after close()" in warnings.single(), warnings.single())
            } finally {
                caches.close()
            }
        }
    }

    @Test
    fun `close with a hung Valkey ends in bounded time and warns once with a count`() {
        StandaloneValkey.start().use { valkey ->
            val entered = AtomicInteger()
            val logger = LinesLogger()
            val runtime = CacheRuntime(logger = logger, checkpoints = Checkpoints(beforeInvalidate = { entered.incrementAndGet() }))
            val caches = SmartCaches.connectTiered(config(valkey), prefix(), runtime)
            var paused = false
            try {
                val texts = caches.texts { "value" }
                valkey.pause()
                paused = true
                runBlocking {
                    val all = (1..BURST).map { async(Dispatchers.Default) { texts.invalidate("k$it") } }
                    awaitCondition("every invalidation started") { entered.get() == BURST }
                    withTimeout(20.seconds) {
                        caches.close()
                        all.awaitAll()
                    }
                }
                val warnings = logger.lines.filter { it.startsWith("WARNING") }
                assertEquals(1, warnings.size, warnings.take(3).toString())
                assertTrue("$BURST changed keys" in warnings.single(), warnings.single())
            } finally {
                if (paused) valkey.unpause()
                caches.close()
            }
        }
    }
}

/** A notice with no answer starts the outage mode, as a read or a write (PLAN §3.2). */
class NoticeWithoutAnswerTest {
    @Test
    fun `a notice with no answer tells the outage mode`() {
        StandaloneValkey.start().use { valkey ->
            val reasons = CopyOnWriteArrayList<String>()
            val connection =
                GlideInvalidationBus.connect(valkey.config(requestTimeout = java.time.Duration.ofSeconds(1)), "c-notice")
            connection.store.connection.limiter.gate =
                object : OutageGate {
                    override val isDown = false

                    override fun noAnswer(reason: String) {
                        reasons += reason
                    }
                }
            var paused = false
            try {
                valkey.pause()
                paused = true
                runBlocking { runCatching { connection.bus.publish("m") } }
                assertEquals(listOf("TimeoutException"), reasons.toList())
            } finally {
                if (paused) valkey.unpause()
                connection.store.connection.close()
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
