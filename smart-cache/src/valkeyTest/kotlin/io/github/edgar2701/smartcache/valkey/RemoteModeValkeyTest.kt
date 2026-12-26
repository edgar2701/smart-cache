// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.GlideL2Store
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val ROUNDS = 10_000
private const val ROUNDS_AT_ONCE = 50

@Serializable
data class Item(
    val id: String,
    val label: String,
)

/**
 * With a real Valkey: two instances of `remote` share the data, on a standalone server and on a cluster.
 * Each test uses its own prefix, so the tests do not see each other's keys.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class RemoteModeContract {
    private lateinit var fixture: ValkeyFixture

    internal abstract fun startFixture(): ValkeyFixture

    @BeforeAll
    fun start() {
        fixture = startFixture()
    }

    @AfterAll
    fun stop() {
        if (::fixture.isInitialized) fixture.close()
    }

    private fun prefix(): String = "t-${UUID.randomUUID().toString().take(8)}"

    private fun open(prefix: String): SmartCaches = SmartCaches.remote(fixture.config(), prefix)

    @Test
    fun `two instances share the data and the second reads it without asking the source`() =
        runBlocking {
            val prefix = prefix()
            val loads = AtomicInteger()
            val a = open(prefix)
            val b = open(prefix)
            try {
                val onA =
                    a.cache<String, Item>(
                        "items",
                        source = { Item(it, "loaded").also { loads.incrementAndGet() } },
                    ) { ttl = 5.minutes }
                val onB =
                    b.cache<String, Item>(
                        "items",
                        source = { Item(it, "other").also { loads.incrementAndGet() } },
                    ) { ttl = 5.minutes }

                assertEquals(Item("1", "loaded"), onA.get("1"))
                assertEquals(Item("1", "loaded"), onB.get("1"), "B reads what A stored")
                assertEquals(1, loads.get())
            } finally {
                a.close()
                b.close()
            }
        }

    @Test
    fun `the key in Valkey is prefix colon cache colon key`() =
        runBlocking {
            val prefix = prefix()
            val caches = open(prefix)
            val raw = GlideL2Store.connect(fixture.config())
            try {
                val items = caches.cache<String, Item>("items", source = { Item(it, "loaded") }) { ttl = 5.minutes }

                items.get("abc")

                assertNotNull(raw.get("$prefix:items:abc"), "the value is stored under prefix:cache:key, without braces")
            } finally {
                caches.close()
                raw.close()
            }
        }

    @Test
    fun `invalidate in one instance is seen by the other, and put too`() =
        runBlocking {
            val prefix = prefix()
            val loads = AtomicInteger()
            val a = open(prefix)
            val b = open(prefix)
            try {
                val onA = a.cache<String, Item>("items", source = { Item(it, "v${loads.incrementAndGet()}") }) { ttl = 5.minutes }
                val onB = b.cache<String, Item>("items", source = { Item(it, "v${loads.incrementAndGet()}") }) { ttl = 5.minutes }

                assertEquals(Item("1", "v1"), onB.get("1"))
                onA.invalidate("1")
                assertEquals(Item("1", "v2"), onB.get("1"), "after the invalidate B asks the source again")

                onA.put("1", Item("1", "put"))
                assertEquals(Item("1", "put"), onB.get("1"))
                assertEquals(2, loads.get())

                onA.write("1") { "saved" }
                assertEquals(Item("1", "v3"), onB.get("1"), "write invalidates too")
            } finally {
                a.close()
                b.close()
            }
        }

    @Test
    fun `a value expires after ttl and the source is asked again`() {
        val prefix = prefix()
        val loads = AtomicInteger()
        val caches = open(prefix)
        val raw = GlideL2Store.connect(fixture.config())
        try {
            val items = caches.cache<String, Item>("items", source = { Item(it, "v${loads.incrementAndGet()}") }) { ttl = 2.seconds }
            runBlocking { items.get("1") }
            assertNotNull(runBlocking { raw.get("$prefix:items:1") })

            awaitCondition("the key $prefix:items:1 expired in Valkey") { runBlocking { raw.get("$prefix:items:1") } == null }

            assertEquals(Item("1", "v2"), runBlocking { items.get("1") })
        } finally {
            caches.close()
            runBlocking { raw.close() }
        }
    }

    @Test
    fun `NX keeps the first value when two instances load at the same time`() =
        runBlocking {
            val prefix = prefix()
            val a = open(prefix)
            val b = open(prefix)
            try {
                val enteredA = CompletableDeferred<Unit>()
                val enteredB = CompletableDeferred<Unit>()
                val releaseA = CompletableDeferred<Unit>()
                val releaseB = CompletableDeferred<Unit>()
                val onA =
                    a.cache<String, Item>("items", source = {
                        enteredA.complete(Unit)
                        releaseA.await()
                        Item(it, "from-A")
                    }) {
                        ttl =
                            5.minutes
                    }
                val onB =
                    b.cache<String, Item>("items", source = {
                        enteredB.complete(Unit)
                        releaseB.await()
                        Item(it, "from-B")
                    }) {
                        ttl =
                            5.minutes
                    }

                val readA = async { onA.get("1") }
                val readB = async { onB.get("1") }
                enteredA.await()
                enteredB.await()
                releaseA.complete(Unit)
                assertEquals(Item("1", "from-A"), readA.await())
                releaseB.complete(Unit)

                assertEquals(Item("1", "from-B"), readB.await(), "B returns what it loaded")
                assertEquals(Item("1", "from-A"), onB.get("1"), "but A's value, stored first, stays in L2")
            } finally {
                a.close()
                b.close()
            }
        }

    @Test
    fun `a value that is not valid for the type in L2 is reloaded and overwritten`() =
        runBlocking {
            val prefix = prefix()
            val caches = open(prefix)
            val raw = GlideL2Store.connect(fixture.config())
            try {
                raw.set("$prefix:items:1", byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()), 5.minutes, onlyIfAbsent = false)
                val items = caches.cache<String, Item>("items", source = { Item(it, "fresh") }) { ttl = 5.minutes }

                assertEquals(Item("1", "fresh"), items.get("1"))
                assertEquals(Item("1", "fresh"), items.get("1"))
            } finally {
                caches.close()
                raw.close()
            }
        }

    /**
     * In each round a load and a `write` of one key run at once: the `write` starts when the load is about to send its
     * `SET`, which every load reaches because each key has its own mark. GLIDE does not keep the order of its calls, so
     * many keys go at once. Whatever the order, at the end L2 holds nothing.
     */
    @Test
    fun `a load and a write of the same key at once never leave the old value in L2`() =
        runBlocking {
            val prefix = prefix()
            val truth = ConcurrentHashMap<String, String>()
            val storing = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
            val notStoring = AtomicInteger()
            val runtime = CacheRuntime(checkpoints = Checkpoints(beforeStore = { storing[it]?.complete(true) }))
            val caches = SmartCaches.connectRemote(fixture.config(), prefix, runtime)
            val raw = GlideL2Store.connect(fixture.config())
            try {
                val texts = caches.cache<String, String>("texts", source = { truth.getValue(it) }) { ttl = 5.minutes }
                val stale =
                    withTimeout(60.seconds) {
                        (0 until ROUNDS).chunked(ROUNDS_AT_ONCE).sumOf { rounds ->
                            rounds
                                .map { round ->
                                    async(Dispatchers.Default) {
                                        val key = "k$round"
                                        truth[key] = "old"
                                        val reached = CompletableDeferred<Boolean>().also { storing[key] = it }
                                        val load = async { texts.get(key) }
                                        // A load that ends before its SET completes it too, so that the round does not hang.
                                        load.invokeOnCompletion { reached.complete(false) }
                                        if (!reached.await()) notStoring.incrementAndGet()
                                        texts.write(key) { truth[key] = "new" }
                                        load.await()
                                        val held = raw.get("$prefix:texts:$key")?.decodeToString()
                                        held != null
                                    }
                                }.awaitAll()
                                .count { it }
                        }
                    }

                assertEquals(0, notStoring.get(), "loads, of $ROUNDS, discarded by the write of another key")
                assertEquals(0, stale, "rounds, of $ROUNDS, that left a value in L2")
            } finally {
                caches.close()
                raw.close()
            }
        }

    @Test
    fun `close stops the timer thread of this remote SmartCaches`() {
        val caches = open(prefix())
        val other = open(prefix())
        try {
            val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 5.minutes }
            val others = other.cache<String, String>("texts", source = { "loaded" }) { ttl = 5.minutes }
            runBlocking {
                texts.get("k")
                others.get("k")
            }
            val thread = caches.timerThread()
            assertNotNull(thread, "a load started the timer")
            assertTrue(thread!!.name.startsWith("smart-cache-timer"), thread.name)
            val otherThread = other.timerThread()!!
            assertTrue(thread !== otherThread, "each SmartCaches has its own thread")

            caches.close()
            thread.join(10_000)

            assertFalse(thread.isAlive, "close() stopped the timer thread")
            assertTrue(otherThread.isAlive, "the other instance keeps its thread")
        } finally {
            caches.close()
            other.close()
        }
    }

    @Test
    fun `String and ByteArray values are stored as they are`() =
        runBlocking {
            val prefix = prefix()
            val caches = open(prefix)
            try {
                val texts = caches.cache<String, String>("texts", source = { null }) { ttl = 5.minutes }
                val blobs = caches.cache<String, ByteArray>("blobs", source = { null }) { ttl = 5.minutes }
                val bytes = ByteArray(300) { it.toByte() }

                texts.put("k", "héllo")
                blobs.put("k", bytes)

                assertEquals("héllo", texts.get("k"))
                assertTrue(bytes.contentEquals(blobs.get("k")))
                assertNull(texts.get("missing"))
            } finally {
                caches.close()
            }
        }
}

class StandaloneRemoteModeTest : RemoteModeContract() {
    override fun startFixture(): ValkeyFixture = StandaloneValkey.start()
}

class ClusterRemoteModeTest : RemoteModeContract() {
    override fun startFixture(): ValkeyFixture = ClusterValkey.start()
}

/** The password is nowhere (the exception, its causes) when the server refuses it, nor when it is right. */
class RemoteModePasswordTest {
    @Test
    fun `a wrong password throws SmartCacheException without the password anywhere, and the right one works`() {
        val right = "right-password-7d1c"
        val wrong = "wrong-password-93ab"
        StandaloneValkey.start(password = right).use { valkey ->
            val error = assertThrows<SmartCacheException> { SmartCaches.remote(valkey.config(password = wrong), "app") }

            val chain = generateSequence<Throwable>(error) { it.cause }.toList()
            val text = chain.joinToString("\n") { "${it.javaClass.name}: ${it.message}" + it.stackTrace.joinToString("\n", "\n") }
            assertFalse(text.contains(wrong), "the wrong password is in the exception")
            assertFalse(text.contains(right), "the right password is in the exception")
            assertFalse(
                ValkeyConfig
                    .host("h")
                    .withPassword(wrong)
                    .toString()
                    .contains(wrong),
            )

            val caches = SmartCaches.remote(valkey.config(password = right), "app")
            try {
                val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 1.minutes }
                assertEquals("loaded", runBlocking { texts.get("k") })
            } finally {
                caches.close()
            }
        }
    }

    @Test
    fun `TLS is on unless tls is false so a TLS client against a plain server never connects and starts in outage mode`() {
        StandaloneValkey.start().use { valkey ->
            val plain = valkey.config()
            val tlsConfig =
                ValkeyConfig
                    .host("127.0.0.1")
                    .withPort(plain.port)
                    .withTls(true)
                    .withRequestTimeout(java.time.Duration.ofSeconds(1))
            val logger = LinesLogger()

            val caches =
                SmartCaches.connectRemote(
                    tlsConfig,
                    "app",
                    io.github.edgar2701.smartcache.internal
                        .CacheRuntime(logger = logger),
                )
            try {
                assertTrue(caches.isInOutage(), "PLAN §2: a wrong TLS setting looks like a server that is down")
                assertTrue(logger.lines.any { it.startsWith("WARNING") && "tls" in it }, logger.lines.toString())
            } finally {
                caches.close()
            }
        }
    }
}
