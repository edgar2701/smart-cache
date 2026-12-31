// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import glide.api.models.exceptions.RequestException
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.GlideConnection
import io.github.edgar2701.smartcache.internal.GlideL2Store
import io.github.edgar2701.smartcache.internal.L2StoreException
import io.github.edgar2701.smartcache.internal.SeedCheck
import io.github.edgar2701.smartcache.internal.sameSlotKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.util.ResourceBundle
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * A `System.Logger` that keeps its lines, to check the warnings of the outage mode. A line of a logged `Throwable` also
 * has its class and message, and those of its causes.
 */
internal class LinesLogger : System.Logger {
    val lines = CopyOnWriteArrayList<String>()

    override fun getName(): String = "lines"

    override fun isLoggable(level: System.Logger.Level): Boolean = true

    override fun log(
        level: System.Logger.Level,
        bundle: ResourceBundle?,
        msg: String?,
        thrown: Throwable?,
    ) {
        lines += "$level $msg" + generateSequence(thrown) { it.cause }.joinToString("") { " | ${it.javaClass.name}: ${it.message}" }
    }

    override fun log(
        level: System.Logger.Level,
        msg: String?,
    ) {
        lines += "$level $msg"
    }

    override fun log(
        level: System.Logger.Level,
        bundle: ResourceBundle?,
        format: String?,
        vararg params: Any?,
    ) {
        lines += "$level $format"
    }
}

/**
 * With a real Valkey (§3.2): the server stops and starts with two instances, and the application starts
 * while the server is stopped, standalone and cluster. Each wait is bounded; the probe runs every 5 s in real time.
 */
class OutageValkeyTest {
    // For the tests that need GLIDE to refuse an order of a cluster that is down: it retries for about 4 s before it
    // does, and on a busy machine for more than 5 s, when the order would time out instead.
    private val refusalTimeout = java.time.Duration.ofSeconds(10)

    private val config1s = { fixture: ValkeyFixture -> fixture.config(requestTimeout = java.time.Duration.ofSeconds(1)) }

    private fun prefix(): String = "o-${UUID.randomUUID().toString().take(8)}"

    private fun SmartCaches.items(loads: AtomicInteger): SmartCache<String, Item> =
        cache("items", source = { Item(it, "v${loads.incrementAndGet()}") }) {
            ttl = 5.minutes
            localTtl = 1.minutes
        }

    /** Like [items] without `localTtl`, which `remote` does not accept. */
    private fun SmartCaches.remoteItems(loads: AtomicInteger): SmartCache<String, Item> =
        cache("items", source = { Item(it, "v${loads.incrementAndGet()}") }) { ttl = 5.minutes }

    private fun awaitRecovered(caches: SmartCaches) {
        awaitCondition("the instance leaves the outage mode", timeout = 45.seconds) { !caches.isInOutage() }
    }

    @Test
    fun `standalone stops and starts with two tiered instances, and the changes made meanwhile reach Valkey`() {
        StandaloneValkey.start().use { valkey ->
            val prefix = prefix()
            val loads = AtomicInteger()
            val a = SmartCaches.tiered(config1s(valkey), prefix)
            val b = SmartCaches.tiered(config1s(valkey), prefix)
            try {
                val onA = a.items(loads)
                val onB = b.items(loads)
                runBlocking {
                    onA.get("1")
                    onB.get("1")
                }
                assertEquals(1L, b.localEntryCount("items"))

                valkey.stop()
                runBlocking {
                    onA.invalidate("1")
                    onA.put("2", Item("2", "put"))
                    onB.get("3")
                }
                assertTrue(a.isInOutage())
                assertTrue(b.isInOutage())
                assertEquals(Item("2", "put"), runBlocking { onA.get("2") }, "the put is served from memory")

                valkey.restart()
                awaitRecovered(a)
                awaitRecovered(b)

                assertEquals("", valkey.cli("GET", "$prefix:items:1"), "the invalidation reached Valkey")
                assertEquals("", valkey.cli("GET", "$prefix:items:2"), "the put is deleted, not written")
                val before = loads.get()
                runBlocking { onB.get("1") }
                assertEquals(before + 1, loads.get(), "B emptied its memory on recovery and asks the source")
            } finally {
                a.close()
                b.close()
            }
        }
    }

    private fun startsDownThenRecovers(
        fixture: ValkeyFixture,
        stop: () -> Unit,
        start: () -> Unit,
    ) {
        val prefix = prefix()
        val loads = AtomicInteger()
        stop()
        val logger = LinesLogger()
        val a = SmartCaches.connectTiered(config1s(fixture), prefix, CacheRuntime(logger = logger))
        var b: SmartCaches? = null
        try {
            assertTrue(a.isInOutage())
            assertEquals(1, logger.lines.count { it.startsWith("WARNING") && "outage mode" in it }, logger.lines.toString())
            val onA = a.items(loads)
            assertEquals(Item("k", "v1"), runBlocking { onA.get("k") }, "served from the source")

            start()
            awaitRecovered(a)

            // A subscribed on recovery: a change made by B reaches the memory of A.
            b = SmartCaches.tiered(config1s(fixture), prefix)
            val onB = b.items(loads)
            runBlocking { onA.get("k") }
            assertEquals(1L, a.localEntryCount("items"))
            runBlocking { onB.invalidate("k") }
            awaitCondition("the notice of B reaches A") { a.localEntryCount("items") == 0L }
        } finally {
            a.close()
            b?.close()
        }
    }

    @Test
    fun `a standalone application started with the server stopped starts in outage mode and subscribes on recovery`() {
        StandaloneValkey.start().use { valkey -> startsDownThenRecovers(valkey, { valkey.stop() }, { valkey.restart() }) }
    }

    @Test
    fun `a cluster application started with every node stopped starts in outage mode and subscribes on recovery`() {
        ClusterValkey.start().use { cluster -> startsDownThenRecovers(cluster, { cluster.stop() }, { cluster.startAgain() }) }
    }

    @Test
    fun `remote started with the server stopped serves from the source and recovers`() {
        StandaloneValkey.start().use { valkey ->
            valkey.stop()
            val caches = SmartCaches.remote(config1s(valkey), prefix())
            try {
                val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 1.minutes }
                assertTrue(caches.isInOutage())
                assertEquals("loaded", runBlocking { texts.get("k") })
                valkey.restart()
                awaitRecovered(caches)
                assertEquals("loaded", runBlocking { texts.get("k") })
            } finally {
                caches.close()
            }
        }
    }

    @Test
    fun `with one primary of the cluster down its keys time out, the instance enters outage mode and catches up later`() {
        ClusterValkey.start().use { cluster ->
            val prefix = prefix()
            val raw = GlideL2Store.connect(config1s(cluster))
            val caches = SmartCaches.tiered(config1s(cluster), prefix)
            try {
                val keys = (0 until 12).map { "k$it" }
                runBlocking { keys.forEach { raw.set("$prefix:items:$it", "old".toByteArray(), 5.minutes, onlyIfAbsent = false) } }
                val onA = caches.items(AtomicInteger())

                cluster.stopNode(cluster.nodePorts.last())
                runBlocking { keys.forEach { onA.invalidate(it) } }
                assertTrue(caches.isInOutage(), "the DEL of a key of the stopped primary timed out")

                cluster.startNode(cluster.nodePorts.last())
                awaitRecovered(caches)
                runBlocking { keys.forEach { assertNull(raw.get("$prefix:items:$it"), "key $it is deleted") } }
            } finally {
                caches.close()
                runBlocking { raw.close() }
            }
        }
    }

    /**
     * A cluster whose configured host is a [SeedForwarder] to its first node: closing it leaves the configured address
     * refusing connections, which the published port of a stopped node does not do (Docker keeps accepting on it).
     */
    private fun ClusterValkey.configThrough(seed: SeedForwarder): ValkeyConfig =
        ValkeyConfig
            .host("127.0.0.1")
            .withPort(seed.port)
            .withTls(false)
            .withCluster(true)
            .withRequestTimeout(java.time.Duration.ofSeconds(1))

    @Test
    fun `with the configured node of the cluster stopped and the cluster healthy, a WRONGTYPE is not an outage`() {
        ClusterValkey.start().use { cluster ->
            SeedForwarder(cluster.port).use { seed ->
                val (configured, live) = cluster.nodePorts
                // Before the client exists, so that it learns the slots where they stay.
                cluster.moveSlotsOff(configured)
                val prefix = prefix()
                val loads = AtomicInteger()
                val logger = LinesLogger()
                val caches = SmartCaches.connectRemote(cluster.configThrough(seed), prefix, CacheRuntime(logger = logger))
                try {
                    val items = caches.remoteItems(loads)
                    assertEquals(Item("before", "v1"), runBlocking { items.get("before") })
                    assertFalse(caches.isInOutage())

                    cluster.stopNode(configured)
                    seed.close()
                    seed.assertRefused()
                    awaitCondition("the rest of the cluster is ok without the configured node") {
                        "cluster_state:ok" in cluster.cliOnNode(live, "cluster", "info")
                    }
                    assertEquals("1", cluster.cliOnNode(live, "-c", "RPUSH", "$prefix:items:list", "x"))

                    assertEquals(Item("list", "v2"), runBlocking { items.get("list") }, "the value of the source")
                    assertFalse(caches.isInOutage(), "a WRONGTYPE is a refusal: ${logger.lines}")
                    assertTrue(logger.lines.any { "RequestException" in it }, "the refusal is logged: ${logger.lines}")

                    assertEquals(Item("after", "v3"), runBlocking { items.get("after") })
                    assertEquals(Item("after", "v3"), runBlocking { items.get("after") }, "read from Valkey, not loaded again")
                    assertEquals("1", cluster.cliOnNode(live, "-c", "EXISTS", "$prefix:items:after"))
                    assertFalse(caches.isInOutage())

                    // A key with a stray brace has no other key in its slot to ask for: a refusal of its read is an outage,
                    // which shows that the read passes its key.
                    assertEquals("1", cluster.cliOnNode(live, "-c", "RPUSH", "$prefix:items:read{", "x"))
                    assertEquals(Item("read{", "v4"), runBlocking { items.get("read{") })
                    assertTrue(caches.isInOutage(), "the refused read of a key with no other key in its slot")
                    awaitRecovered(caches)

                    // Reads are answered and writes refused: only the SET of the load fails.
                    cluster.nodePorts.drop(1).forEach {
                        assertEquals("OK", cluster.cliOnNode(it, "config", "set", "min-replicas-to-write", "1"))
                    }
                    assertEquals(Item("load", "v5"), runBlocking { items.get("load") })
                    assertTrue(caches.isInOutage(), "the refused SET of a load counts as no answer, although its slot answers reads")
                } finally {
                    caches.close()
                }
            }
        }
    }

    @Test
    fun `with every node of the cluster stopped, an operation enters the outage mode`() {
        ClusterValkey.start().use { cluster ->
            SeedForwarder(cluster.port).use { seed ->
                val loads = AtomicInteger()
                val caches = SmartCaches.remote(cluster.configThrough(seed), prefix())
                try {
                    val items = caches.remoteItems(loads)
                    assertEquals(Item("before", "v1"), runBlocking { items.get("before") })
                    assertFalse(caches.isInOutage())

                    cluster.stop()
                    seed.close()
                    seed.assertRefused()

                    assertEquals(Item("k", "v2"), runBlocking { items.get("k") }, "served from the source")
                    assertTrue(caches.isInOutage())
                } finally {
                    caches.close()
                }
            }
        }
    }

    @Test
    fun `with the configured node stopped and still owning its slots, invalidations are left pending, not refused`() {
        ClusterValkey.start().use { cluster ->
            SeedForwarder(cluster.port).use { seed ->
                val (configured, live) = cluster.nodePorts
                val prefix = prefix()
                val ids = (0 until 12).map { "k$it" }
                val keys = ids.map { "$prefix:items:$it" }
                // With three primaries each owns a third of the slots, in order: the keys reach all three.
                val owners = keys.map { cluster.cli("cluster", "keyslot", it).toInt() * 3 / 16384 }.toSet()
                assertEquals(setOf(0, 1, 2), owners, "keys of the three primaries")
                // With this timeout GLIDE gives up on a stopped node before requestTimeout, with a RequestException; with the
                // default of 1 s it would be a TimeoutException.
                val config = cluster.configThrough(seed).withRequestTimeout(refusalTimeout)
                val caches = SmartCaches.tiered(config, prefix)
                try {
                    val items = caches.items(AtomicInteger())
                    keys.forEach { assertEquals("OK", cluster.cliOnNode(configured, "-c", "SET", it, "old", "PX", "300000")) }

                    cluster.stopNode(configured)
                    seed.close()
                    seed.assertRefused()
                    awaitCondition("a live node reports the cluster down", timeout = 60.seconds) {
                        "cluster_state:fail" in cluster.cliOnNode(live, "cluster", "info")
                    }

                    runBlocking { ids.forEach { items.invalidate(it) } }
                    assertTrue(caches.isInOutage(), "a DEL of a cluster that is down is not a refusal")
                    assertEquals(ids.size, caches.pendingCount(), "every key is pending")

                    // The seed stays closed: the client exists and reaches the nodes it discovered.
                    cluster.startNode(configured)
                    awaitRecovered(caches)
                    assertEquals(0, caches.pendingCount())
                    // A DEL of the recovery can still be refused while the node comes back: it is then retried (§3.2).
                    keys.forEach {
                        awaitCondition("the old value of $it is gone") { cluster.cliOnNode(live, "-c", "EXISTS", it) == "0" }
                    }
                } finally {
                    caches.close()
                }
            }
        }
    }

    @Test
    fun `with reads allowed while the cluster is down, a put, an invalidate and the SET of a load are not taken for refused`() {
        ClusterValkey.start().use { cluster ->
            SeedForwarder(cluster.port).use { seed ->
                val (configured, live, other) = cluster.nodePorts
                cluster.nodePorts.forEach {
                    assertEquals("OK", cluster.cliOnNode(it, "config", "set", "cluster-allow-reads-when-down", "yes"))
                }
                val prefix = prefix()
                // Keys of the two nodes that stay: the first node owns the first third of the slots.
                val ids =
                    (0 until 40)
                        .map { "k$it" }
                        .filter { cluster.cli("cluster", "keyslot", "$prefix:items:$it").toInt() * 3 / 16384 > 0 }
                        .take(7)
                val putId = ids[4]
                val changedLaterId = ids[5]
                // Not in Valkey: its get is answered, and the SET of its load is the order that fails.
                val absentId = ids[6]
                val invalidated = ids.take(4)
                val keys = ids.minus(absentId).map { "$prefix:items:$it" }
                val config = cluster.configThrough(seed).withRequestTimeout(refusalTimeout)
                // One instance for each kind of order, so that each is the first order of its instance that fails.
                val invalidating = SmartCaches.tiered(config, prefix)
                val putting = SmartCaches.tiered(config, prefix)
                val loading = SmartCaches.tiered(config, prefix)
                try {
                    val onInvalidating = invalidating.items(AtomicInteger())
                    val onPutting = putting.items(AtomicInteger())
                    val onLoading = loading.items(AtomicInteger())
                    keys.forEach { assertEquals("OK", cluster.cliOnNode(configured, "-c", "SET", it, "old", "PX", "300000")) }

                    cluster.stopNode(configured)
                    seed.close()
                    seed.assertRefused()
                    awaitCondition("the two live nodes report the cluster down", timeout = 60.seconds) {
                        listOf(live, other).all { "cluster_state:fail" in cluster.cliOnNode(it, "cluster", "info") }
                    }
                    assertEquals("old", cluster.cliOnNode(live, "-c", "GET", keys.first()), "premise: reads are answered")

                    assertFalse(invalidating.isInOutage())
                    assertFalse(putting.isInOutage())
                    // Everything about `invalidating` comes before the put: its probe runs 5 s after it enters outage mode, and
                    // while a recovery is at work its pending keys are not counted.
                    val firstInvalidate = runCatching { runBlocking { onInvalidating.invalidate(invalidated.first()) } }
                    assertNull(firstInvalidate.exceptionOrNull(), "the invalidate is not taken for refused")
                    assertTrue(invalidating.isInOutage())
                    assertEquals(1, invalidating.pendingCount(), "the first invalidation is pending")
                    runBlocking { invalidated.drop(1).forEach { onInvalidating.invalidate(it) } }
                    assertEquals(invalidated.size, invalidating.pendingCount(), "every invalidation is pending")
                    val firstPut = runCatching { runBlocking { onPutting.put(putId, Item(putId, "put")) } }
                    assertNull(firstPut.exceptionOrNull(), "the put is not taken for refused")
                    assertTrue(putting.isInOutage())
                    assertEquals(1, putting.pendingCount(), "the put is pending")

                    val absentKey = "$prefix:items:$absentId"
                    assertEquals("0", cluster.cliOnNode(live, "-c", "EXISTS", absentKey), "premise: its get is answered, with nothing")
                    assertFalse(loading.isInOutage())
                    assertEquals(Item(absentId, "v1"), runBlocking { onLoading.get(absentId) }, "the value of the source")
                    assertTrue(loading.isInOutage(), "the SET of a load in a cluster that is down is not a refusal")
                    assertEquals(0, loading.pendingCount(), "a load is not a change")
                    runBlocking { onLoading.invalidate(changedLaterId) }
                    assertEquals(1, loading.pendingCount(), "the later invalidation is pending")

                    cluster.startNode(configured)
                    awaitRecovered(invalidating)
                    awaitRecovered(putting)
                    awaitRecovered(loading)
                    assertEquals(0, invalidating.pendingCount())
                    assertEquals(0, putting.pendingCount())
                    assertEquals(0, loading.pendingCount())
                    keys.forEach {
                        awaitCondition("the old value of $it is gone") { cluster.cliOnNode(live, "-c", "EXISTS", it) == "0" }
                    }
                } finally {
                    invalidating.close()
                    putting.close()
                    loading.close()
                }
            }
        }
    }

    /** One id for each of the three primaries, in the order of the nodes: each owns a third of the slots. */
    private fun ClusterValkey.idOfEachNode(prefix: String): List<String> {
        val ids = (0 until 40).map { "k$it" }
        return (0..2).map { node -> ids.first { cli("cluster", "keyslot", "$prefix:items:$it").toInt() * 3 / 16384 == node } }
    }

    private fun ClusterValkey.awaitDown(nodes: List<Int>) {
        awaitCondition("the live nodes report the cluster down", timeout = 60.seconds) {
            nodes.all { "cluster_state:fail" in cliOnNode(it, "cluster", "info") }
        }
    }

    /** An `invalidate`, a `put` and a `write`, sent at once and in that order; [afterSending] runs before their answers. */
    private fun changeAtOnce(
        items: SmartCache<String, Item>,
        ids: List<String>,
        afterSending: (List<Deferred<Result<Unit>>>) -> Unit = {},
    ): List<Throwable?> =
        runBlocking {
            val (invalidated, put, written) = ids
            val orders =
                listOf<suspend () -> Unit>(
                    { items.invalidate(invalidated) },
                    { items.put(put, Item(put, "put")) },
                    { items.write(written) { } },
                ).map { order -> async(start = CoroutineStart.UNDISPATCHED) { runCatching { order() } } }
            afterSending(orders)
            orders.map { it.await().exceptionOrNull() }
        }

    private fun assertRefused(
        errors: List<Throwable?>,
        caches: SmartCaches,
    ) {
        assertEquals(
            listOf(SmartCacheException::class.java, SmartCacheException::class.java, null),
            errors.map { it?.javaClass },
            "invalidate and put throw, the write whose block completed does not: $errors",
        )
        assertFalse(caches.isInOutage(), "a refused change is not outage mode")
        assertEquals(0, caches.pendingCount())
    }

    private fun ClusterValkey.awaitDeleted(
        node: Int,
        keys: List<String>,
    ) {
        keys.forEach {
            awaitCondition("the old value of $it is gone", timeout = 45.seconds) { cliOnNode(node, "-c", "EXISTS", it) == "0" }
        }
    }

    @Test
    fun `with another node of the cluster stopped, refused changes are retried and none is lost once it is back`() {
        ClusterValkey.start().use { cluster ->
            val (configured, live, stopped) = cluster.nodePorts
            val prefix = prefix()
            val ids = cluster.idOfEachNode(prefix)
            val keys = ids.map { "$prefix:items:$it" }
            val config = cluster.config(requestTimeout = refusalTimeout)
            val caches = SmartCaches.tiered(config, prefix)
            try {
                val items = caches.items(AtomicInteger())
                keys.forEach { assertEquals("OK", cluster.cliOnNode(configured, "-c", "SET", it, "old", "PX", "300000")) }

                cluster.stopNode(stopped)
                cluster.awaitDown(listOf(configured, live))

                assertRefused(changeAtOnce(items, ids), caches)

                cluster.startNode(stopped)
                cluster.awaitDeleted(configured, keys)
            } finally {
                caches.close()
            }
        }
    }

    @Test
    fun `changes sent while the configured node is down, which replies by the time they fail, are not lost`() {
        ClusterValkey.start().use { cluster ->
            val (configured, live, other) = cluster.nodePorts
            SeedForwarder(cluster.port).use { seed ->
                val prefix = prefix()
                val ids = cluster.idOfEachNode(prefix)
                val keys = ids.map { "$prefix:items:$it" }
                val config = cluster.configThrough(seed).withRequestTimeout(refusalTimeout)
                val caches = SmartCaches.tiered(config, prefix)
                var back: SeedForwarder? = null
                try {
                    val items = caches.items(AtomicInteger())
                    keys.forEach { assertEquals("OK", cluster.cliOnNode(configured, "-c", "SET", it, "old", "PX", "300000")) }

                    cluster.stopNode(configured)
                    seed.close()
                    seed.assertRefused()
                    cluster.awaitDown(listOf(live, other))

                    val errors =
                        changeAtOnce(items, ids) { orders ->
                            // The configured address answers again before any order has failed.
                            back = SeedForwarder(cluster.port, listenPort = seed.port)
                            assertTrue(orders.all { it.isActive }, "premise: no order has ended yet")
                        }

                    assertRefused(errors, caches)

                    cluster.startNode(configured)
                    cluster.awaitDeleted(live, keys)
                } finally {
                    back?.close()
                    caches.close()
                }
            }
        }
    }

    @Test
    fun `with reads allowed, a refused get and then a change in a cluster that is down leave nothing lost`() {
        ClusterValkey.start().use { cluster ->
            val (configured, live, other) = cluster.nodePorts
            cluster.nodePorts.forEach {
                assertEquals("OK", cluster.cliOnNode(it, "config", "set", "cluster-allow-reads-when-down", "yes"))
            }
            SeedForwarder(cluster.port).use { seed ->
                val prefix = prefix()
                val ids = cluster.idOfEachNode(prefix)
                val keys = ids.map { "$prefix:items:$it" }
                // A list, in a node that stays: a GET of it is refused with WRONGTYPE.
                val listId =
                    (0 until 40).map { "list$it" }.first {
                        cluster.cli("cluster", "keyslot", "$prefix:items:$it").toInt() * 3 / 16384 > 0
                    }
                val config = cluster.configThrough(seed).withRequestTimeout(refusalTimeout)
                val caches = SmartCaches.tiered(config, prefix)
                var back: SeedForwarder? = null
                try {
                    // No value for the list: its load stores nothing, so the refused GET is the only order of that `get`. The SET
                    // of a load, refused with no seed answering, would be an outage.
                    val items =
                        caches.cache<String, Item>("items", source = { if (it == listId) null else Item(it, "v1") }) {
                            ttl = 5.minutes
                            localTtl = 1.minutes
                        }
                    keys.forEach { assertEquals("OK", cluster.cliOnNode(configured, "-c", "SET", it, "old", "PX", "300000")) }
                    assertEquals("1", cluster.cliOnNode(configured, "-c", "RPUSH", "$prefix:items:$listId", "x"))

                    cluster.stopNode(configured)
                    seed.close()
                    seed.assertRefused()
                    cluster.awaitDown(listOf(live, other))

                    assertNull(runBlocking { items.get(listId) }, "the answer of the source")
                    assertFalse(caches.isInOutage(), "a WRONGTYPE that the slot answers is a refusal")

                    back = SeedForwarder(cluster.port, listenPort = seed.port)
                    // The invalidate goes first to a node that stays.
                    assertRefused(changeAtOnce(items, ids.drop(1) + ids.first()), caches)

                    cluster.startNode(configured)
                    cluster.awaitDeleted(live, keys)
                } finally {
                    back?.close()
                    caches.close()
                }
            }
        }
    }

    @Test
    fun `the auxiliary key of a key is another key of the same slot of the cluster`() {
        ClusterValkey.start().use { cluster ->
            for (key in listOf("app:users:1", "app:items:k7", "app:users:{42}", "app:{tenant}:users:1", "app:users:a b")) {
                val auxiliary = checkNotNull(sameSlotKey(key))
                assertNotEquals(key, auxiliary)
                assertEquals(cluster.cli("cluster", "keyslot", key), cluster.cli("cluster", "keyslot", auxiliary), key)
            }
        }
    }

    @Test
    fun `with no seed answering, only a refused read is probed, on its own slot, and any other order counts as no answer`() {
        ClusterValkey.start().use { cluster ->
            val config = cluster.config()
            // A check of the seeds that finds none, over a healthy cluster: only the probe through the client decides.
            val noSeed = SeedCheck(addresses = { listOf(InetSocketAddress("127.0.0.1", cluster.port)) }, answers = { false })
            val client = GlideL2Store.connectClient(config, GlideL2Store.CONNECT_TIMEOUT, null)
            val connection = GlideConnection(config, null, noSeed, client)
            try {
                val refused = CompletableFuture<String?>().apply { completeExceptionally(RequestException("x")) }

                fun countsAsNoAnswer(order: suspend () -> Any?): Boolean =
                    assertThrows<L2StoreException> { runBlocking { order() } }.unavailable

                assertFalse(countsAsNoAnswer { connection.call(reads = "app:users:1") { refused } }, "its slot answers")
                assertFalse(countsAsNoAnswer { connection.call(reads = "app:users:{42}") { refused } }, "its slot answers")
                assertTrue(countsAsNoAnswer { connection.call(reads = "app:users:{") { refused } }, "no key of its slot can be asked for")
                // Their slot answers too, and so would a PING.
                val noAnswer =
                    mapOf(
                        "a change" to countsAsNoAnswer { connection.call(writes = "app:users:1") { refused } },
                        "the SET of a load" to countsAsNoAnswer { connection.callLoaded("app:users:1", { true }) { refused } },
                        "an order without a key, such as PUBLISH" to countsAsNoAnswer { connection.call { refused } },
                    )
                assertEquals(noAnswer.mapValues { true }, noAnswer)
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `a DEL refused with NOREPLICAS during the recovery does not leave the old value being served, and is retried`() {
        StandaloneValkey.start().use { valkey ->
            val prefix = prefix()
            val key = "$prefix:items:1"
            val loads = AtomicInteger()
            val caches = SmartCaches.tiered(config1s(valkey), prefix)
            try {
                val onA = caches.items(loads)
                assertEquals(Item("1", "v1"), runBlocking { onA.get("1") })
                val old = valkey.cli("GET", key)
                assertTrue(old.isNotEmpty(), "Valkey holds the old value")

                // Writes are held, so the DEL gets no answer. It is run at the unpause, after the replicas are required:
                // without any, Valkey refuses it, and every later write, with NOREPLICAS.
                valkey.cli("CLIENT", "PAUSE", "30000", "WRITE")
                runBlocking { onA.invalidate("1") }
                assertTrue(caches.isInOutage(), "the DEL got no answer")
                valkey.cli("CONFIG", "SET", "min-replicas-to-write", "1")
                valkey.cli("CLIENT", "UNPAUSE")

                awaitRecovered(caches)
                assertEquals(old, valkey.cli("GET", key), "the DEL was refused: Valkey still holds the old value")
                assertEquals(Item("1", "v2"), runBlocking { onA.get("1") }, "the new value while the key is undeleted")

                valkey.cli("CONFIG", "SET", "min-replicas-to-write", "0")
                awaitCondition("the retried DEL removes the old value from Valkey") { valkey.cli("GET", key).isEmpty() }
            } finally {
                caches.close()
            }
        }
    }

    @Test
    fun `a wrong TLS setting on a cluster throws, because a seed answers by TCP`() {
        ClusterValkey.start().use { cluster ->
            val tls =
                ValkeyConfig
                    .host("127.0.0.1")
                    .withPort(cluster.port)
                    .withTls(true)
                    .withCluster(true)
                    .withRequestTimeout(java.time.Duration.ofSeconds(1))
            assertThrows<SmartCacheException> { SmartCaches.remote(tls, "app") }
        }
    }

    @Test
    fun `ACL users - without INFO it throws, without SUBSCRIBE tiered stays in outage mode, NOAUTH throws`() {
        val admin = UUID.randomUUID().toString()
        val userCredential = UUID.randomUUID().toString()
        StandaloneValkey.start(password = admin).use { valkey ->
            valkey.cli("ACL", "SETUSER", "noinfo", "on", ">$userCredential", "~*", "&*", "+@all", "-info")
            valkey.cli("ACL", "SETUSER", "nosub", "on", ">$userCredential", "~*", "&*", "+@all", "-subscribe")
            val base = valkey.config()

            fun user(name: String) =
                ValkeyConfig
                    .host("127.0.0.1")
                    .withPort(base.port)
                    .withCredentials(name, userCredential)
                    .withTls(false)
                    .withRequestTimeout(java.time.Duration.ofSeconds(1))

            assertThrows<SmartCacheException> { SmartCaches.remote(user("noinfo"), "app") }
            assertThrows<SmartCacheException> {
                SmartCaches.remote(ValkeyConfig.host("127.0.0.1").withPort(base.port).withTls(false), "app")
            }

            val remote = SmartCaches.remote(user("nosub"), "app")
            try {
                assertFalse(remote.isInOutage(), "remote does not subscribe")
            } finally {
                remote.close()
            }
            val logger = LinesLogger()
            val tiered = SmartCaches.connectTiered(user("nosub"), "app", CacheRuntime(logger = logger))
            try {
                assertTrue(tiered.isInOutage())
                assertTrue(logger.lines.any { it.startsWith("WARNING") && "outage mode" in it }, logger.lines.toString())
            } finally {
                tiered.close()
            }
        }
    }
}
