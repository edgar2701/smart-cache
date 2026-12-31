// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.OutageEndedEvent
import io.github.edgar2701.smartcache.OutageStartedEvent
import io.github.edgar2701.smartcache.RefusedChangesEvent
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCacheListener
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * §3.3 and §3.4 with a real failover: a cluster with one replica per primary whose primary is killed or hands over, a
 * server that becomes a replica, and the notices of `tiered` after a promotion.
 *
 * Every value of a key carries the number of its last change (`key=v3;`), so that an old one cannot be taken for a new
 * one. The limits of the waits come from what was measured with GLIDE 2.6.0 and Valkey 9.2.1 and a
 * `cluster-node-timeout` of 3 s: the replica of a killed primary takes over in about 5 s, and the instances are back in
 * normal mode at most 7 s after the kill; `CLUSTER FAILOVER` takes under 1 s. The limits leave room for a slow runner.
 */
class FailoverValkeyTest {
    private class Events : SmartCacheListener {
        val outages = CopyOnWriteArrayList<String>()
        val refusals = CopyOnWriteArrayList<RefusedChangesEvent>()

        override fun onOutageStarted(event: OutageStartedEvent) {
            outages += "start"
        }

        override fun onOutageEnded(event: OutageEndedEvent) {
            outages += "end"
        }

        override fun onRefusedChanges(event: RefusedChangesEvent) {
            refusals += event
        }

        fun refused(): Long = refusals.sumOf { it.refused }

        fun deleted(): Long = refusals.sumOf { it.deleted }

        fun expired(): Long = refusals.sumOf { it.expired }

        fun untracked(): Long = refusals.sumOf { it.untracked }

        /** Whether each cache has closed all that it counted as refused and has nothing waiting (§3.2). */
        fun addUp(): Boolean =
            refusals.groupBy { it.cacheName }.values.all { events ->
                events.sumOf { it.refused } == events.sumOf { it.deleted + it.expired + it.untracked } &&
                    events.last().waiting == 0
            }

        override fun toString(): String =
            "outages=$outages refusals=" +
                refusals.joinToString(prefix = "[", postfix = "]") {
                    "${it.cacheName}: refused=${it.refused} deleted=${it.deleted} expired=${it.expired} " +
                        "untracked=${it.untracked} waiting=${it.waiting} reason=${it.reason}"
                }
    }

    /** The source of the caches: the number of the last change of each key. */
    private class Truth {
        private val versions = ConcurrentHashMap<String, Int>()

        fun value(key: String): String = "$key=v${versions.getOrDefault(key, 1)};"

        fun change(key: String): String {
            versions.merge(key, 2) { old, _ -> old + 1 }
            return value(key)
        }
    }

    private class Mode(
        val name: String,
        /** `null` in `remote`, which has no memory in normal mode. */
        val localTtl: Duration?,
        val open: (ValkeyConfig, String, SmartCacheListener) -> SmartCaches,
    ) {
        /** The longest that another instance may go on serving an old value from its memory. */
        val memory: Duration get() = localTtl ?: Duration.ZERO
    }

    private fun remote() = Mode("remote", null) { config, prefix, listener -> SmartCaches.remote(config, prefix, listener) }

    private fun tiered(localTtl: Duration) =
        Mode("tiered", localTtl) { config, prefix, listener -> SmartCaches.tiered(config, prefix, listener) }

    private fun prefix(): String = "f-${UUID.randomUUID().toString().take(8)}"

    private fun Mode.cacheOf(
        caches: SmartCaches,
        name: String,
        truth: Truth,
        life: Duration,
    ): SmartCache<String, String> {
        val memory = localTtl
        return caches.cache<String, String>(name, source = { truth.value(it) }) {
            ttl = life
            if (memory != null) localTtl = memory
        }
    }

    /** The client is configured with an address that can really refuse: Docker goes on accepting on a dead node. */
    private fun configThrough(seed: SeedForwarder): ValkeyConfig =
        ValkeyConfig
            .host("127.0.0.1")
            .withPort(seed.port)
            .withTls(false)
            .withCluster(true)
            .withRequestTimeout(java.time.Duration.ofSeconds(1))

    /** Changes [key] in the source and tells the cache, by one of the three ways. A refusal of Valkey is returned. */
    private suspend fun SmartCache<String, String>.change(
        truth: Truth,
        key: String,
        way: Int,
    ): SmartCacheException? =
        try {
            when (way % 3) {
                0 -> {
                    truth.change(key)
                    invalidate(key)
                }

                1 -> {
                    put(key, truth.change(key))
                }

                else -> {
                    write(key) { truth.change(key) }
                }
            }
            null
        } catch (refusal: SmartCacheException) {
            refusal
        }

    /**
     * Changes by `a` and reads by both instances, one key after another, until [Job.cancel]. It counts, by [phase], the
     * changes of keys of [watched] that began and ended in that phase.
     */
    private fun CoroutineScope.traffic(
        onA: SmartCache<String, String>,
        onB: SmartCache<String, String>,
        truth: Truth,
        keys: List<String>,
        watched: Set<String>,
        phase: () -> String,
        finished: ConcurrentHashMap<String, AtomicInteger>,
    ): Job =
        launch(Dispatchers.Default) {
            var turn = 0
            while (isActive) {
                val key = keys[turn % keys.size]
                val before = phase()
                val refusal = onA.change(truth, key, turn)
                if (refusal == null && key in watched && before == phase()) {
                    finished.getOrPut(before) { AtomicInteger() }.incrementAndGet()
                }
                onB.get(key)
                onA.get(keys[(turn + 1) % keys.size])
                turn++
                delay(10.milliseconds) // The pace of the traffic, not a wait for anything.
            }
        }

    private fun awaitFinished(
        finished: ConcurrentHashMap<String, AtomicInteger>,
        phase: String,
        count: Int,
    ) = awaitCondition("$count changes of the watched keys finish in the phase '$phase', got $finished", timeout = 45.seconds) {
        (finished[phase]?.get() ?: 0) >= count
    }

    /** Waits until both instances are back in normal mode, have said so, and have closed every refused change. */
    private fun awaitSettled(
        mode: String,
        instances: List<Pair<SmartCaches, Events>>,
    ) {
        instances.forEachIndexed { index, (caches, events) ->
            awaitCondition("$mode: instance $index is in normal mode and its events add up: $events", timeout = 60.seconds) {
                !caches.isInOutage() && events.outages.lastOrNull() != "start" && events.addUp()
            }
        }
    }

    private fun assertEvents(
        mode: String,
        events: Events,
    ) {
        events.outages.forEachIndexed { index, call ->
            assertEquals(if (index % 2 == 0) "start" else "end", call, "$mode: start and end alternate: $events")
        }
        assertEquals(0, events.outages.size % 2, "$mode: the last outage event is an end: $events")
        assertEquals(events.refused(), events.deleted() + events.expired(), "$mode: $events")
        assertEquals(0L, events.untracked(), "$mode: nothing is closed or over the limit: $events")
    }

    /** The keys of [keys] that [cache] does not serve with the value of their last change. */
    private fun stale(
        cache: SmartCache<String, String>,
        truth: Truth,
        keys: List<String>,
    ): List<String> =
        runBlocking {
            keys.mapNotNull { key ->
                cache.get(key).let {
                    if (it ==
                        truth.value(key)
                    ) {
                        null
                    } else {
                        "$key read $it"
                    }
                }
            }
        }

    private fun awaitCurrent(
        message: String,
        timeout: Duration,
        cache: SmartCache<String, String>,
        truth: Truth,
        keys: List<String>,
    ) {
        var last = emptyList<String>()
        try {
            awaitCondition(message, timeout) {
                last = stale(cache, truth, keys)
                last.isEmpty()
            }
        } catch (failure: AssertionError) {
            throw AssertionError("${failure.message}; still old: $last", failure)
        }
    }

    /** Some keys of [cache] whose primary is [victim] and some of the other primaries. */
    private fun ClusterValkey.keysFor(
        prefix: String,
        cache: String,
        victim: Int,
        onVictim: Int,
        elsewhere: Int,
    ): Pair<List<String>, List<String>> {
        val primaries = primariesOf((0 until 200).map { "$prefix:$cache:$cache$it" })
        val (there, others) = primaries.entries.partition { it.value == victim }
        assertTrue(there.size >= onVictim && others.size >= elsewhere, "keys on both sides of the port $victim: $primaries")

        fun names(entries: List<Map.Entry<String, Int>>) = entries.map { it.key.substringAfterLast(':') }
        return names(there.take(onVictim)) to names(others.take(elsewhere))
    }

    private fun ClusterValkey.stored(key: String): String = cliOnNode(liveNodes().first(), "-c", "GET", key)

    /**
     * The strong result: Valkey holds, for each of [keys] of the cache under [start], nothing or the value of its last
     * change (what a `put` stored in normal mode), never an older one.
     */
    private fun ClusterValkey.assertNothingOld(
        message: String,
        start: String,
        truth: Truth,
        keys: List<String>,
    ) {
        assertEquals(emptyList<String>(), old(start, truth, keys), message)
    }

    /** As [assertNothingOld], but waits up to 30 s for the old values to be gone. */
    private fun ClusterValkey.awaitNothingOld(
        message: String,
        start: String,
        truth: Truth,
        keys: List<String>,
    ) {
        var last = emptyList<String>()
        try {
            awaitCondition(message, 30.seconds) {
                last = old(start, truth, keys)
                last.isEmpty()
            }
        } catch (failure: AssertionError) {
            throw AssertionError("${failure.message}; still old: $last", failure)
        }
    }

    private fun ClusterValkey.old(
        start: String,
        truth: Truth,
        keys: List<String>,
    ): List<String> =
        keys.mapNotNull { key ->
            val stored = stored("$start:$key")
            if (stored.isEmpty() || truth.value(key) in stored) null else "$key holds '$stored'"
        }

    /** The primary to take down: the configured node, or the first of the others. */
    private fun ClusterValkey.victim(configured: Boolean): Int {
        val victim = if (configured) port else nodePorts.first { it != port && replicationInfo(it)["role"] == "master" }
        assertEquals("master", replicationInfo(victim)["role"], "the node on port $victim is a primary")
        return victim
    }

    @Test
    fun `a killed primary is replaced and no finished change stays old longer than promised`() {
        // Both ways around: the client is configured with the node that dies, or with another one.
        killedPrimary(remote(), configuredDies = false)
        killedPrimary(tiered(localTtl = 5.seconds), configuredDies = true)
    }

    private fun killedPrimary(
        mode: Mode,
        configuredDies: Boolean,
    ) {
        ClusterValkey.startWithReplicas(nodeTimeout = 3.seconds).use { cluster ->
            SeedForwarder(cluster.port).use { seed ->
                val name = mode.name
                val prefix = prefix()
                val truth = Truth()
                val victim = cluster.victim(configuredDies)
                val replica = cluster.replicaOf(victim)
                val eventsA = Events()
                val eventsB = Events()
                mode.open(configThrough(seed), prefix, eventsA).use { a ->
                    mode.open(configThrough(seed), prefix, eventsB).use { b ->
                        // The ttl of the traffic keys, changed with the primary alive: the bound of §3.4.
                        val short = 20.seconds
                        // The ttl of the lost keys, stored before the kill: the old value must not expire before the
                        // promotion is checked, so it is longer than the 60 s that awaitPromoted allows.
                        val long = 75.seconds
                        val trafficA = mode.cacheOf(a, "traffic", truth, short)
                        val trafficB = mode.cacheOf(b, "traffic", truth, short)
                        val lostA = mode.cacheOf(a, "lost", truth, long)
                        val lostB = mode.cacheOf(b, "lost", truth, long)
                        // Long: an old value that the library did not delete would still be there.
                        val deadA = mode.cacheOf(a, "dead", truth, 10.minutes)
                        val deadB = mode.cacheOf(b, "dead", truth, 10.minutes)

                        val (trafficThere, trafficElsewhere) = cluster.keysFor(prefix, "traffic", victim, 6, 4)
                        val (lost, _) = cluster.keysFor(prefix, "lost", victim, 3, 0)
                        val (deadThere, deadElsewhere) = cluster.keysFor(prefix, "dead", victim, 6, 3)
                        val dead = deadThere + deadElsewhere
                        runBlocking {
                            dead.forEach {
                                deadA.get(it)
                                deadB.get(it)
                            }
                        }

                        val phase =
                            java.util.concurrent.atomic
                                .AtomicReference("alive")
                        val finished = ConcurrentHashMap<String, AtomicInteger>()
                        var lostAt = TimeSource.Monotonic.markNow()
                        runBlocking {
                            val traffic =
                                traffic(
                                    trafficA,
                                    trafficB,
                                    truth,
                                    trafficThere + trafficElsewhere,
                                    trafficThere.toSet(),
                                    phase::get,
                                    finished,
                                )
                            awaitFinished(finished, "alive", 10)
                            lost.forEach {
                                lostA.get(it)
                                lostB.get(it)
                            }
                            cluster.awaitReplicated()
                            dead.forEach {
                                assertTrue(truth.value(it) in cluster.stored("$prefix:dead:$it"), "$name: $it is in Valkey")
                            }

                            // §3.4, forced: the primary confirms deletions that its replica never receives. The replica
                            // is frozen for much less than the node timeout, and finds the primary dead when it wakes up.
                            phase.set("dying")
                            val replicaProcess = cluster.processId(replica)
                            cluster.signal(replica, "STOP", replicaProcess)
                            try {
                                cluster.cliOnNode(victim, "client", "kill", "type", "replica")
                                lostAt = TimeSource.Monotonic.markNow()
                                lost.forEach {
                                    truth.change(it)
                                    lostA.invalidate(it)
                                    assertEquals("", cluster.cliOnNode(victim, "GET", "$prefix:lost:$it"), "$name: confirmed")
                                }
                                cluster.kill(victim)
                                if (configuredDies) seed.close()
                            } finally {
                                cluster.signal(replica, "CONT", replicaProcess)
                            }
                            phase.set("dead")

                            // Changes made once the primary is dead. None of these keys is read until the recovery.
                            dead.forEachIndexed { way, key -> deadA.change(truth, key, way) }

                            cluster.awaitPromoted(replica)
                            phase.set("promoted")
                            // The deletions that the dead primary confirmed and nobody else got: the old value is back.
                            lost.forEach {
                                val stored = cluster.stored("$prefix:lost:$it")
                                assertTrue("$it=v1;" in stored, "$name: the deletion of $it was lost, stored '$stored'")
                            }
                            awaitSettled(name, listOf(a to eventsA, b to eventsB))
                            phase.set("recovered")
                            awaitFinished(finished, "recovered", 10)
                            traffic.cancelAndJoin()
                        }
                        val stopped = TimeSource.Monotonic.markNow()
                        awaitSettled(name, listOf(a to eventsA, b to eventsB))

                        assertTrue((finished["dead"]?.get() ?: 0) > 0, "$name: changes while the primary was dead: $finished")
                        assertTrue("start" in eventsA.outages, "$name: the failover was an outage for a: $eventsA")

                        // Strong result for what changed with the primary already dead: deleted by the recovery.
                        cluster.assertNothingOld("$name: port $victim, $eventsA", "$prefix:dead", truth, dead)
                        assertEquals(emptyList<String>(), stale(deadA, truth, dead), "$name: $eventsA")
                        // Another instance may serve its memory for up to localTtl if it lost the notice.
                        awaitCurrent("$name: b reads the changes made while dead", mode.memory + 5.seconds, deadB, truth, dead)

                        // Everything else that finished goes away within ttl (ttl + localTtl in tiered) of the last change,
                        // with margin for the runner. Checked first: its bound ends long before the one of the lost keys.
                        val bound = short + mode.memory + 10.seconds
                        for (cache in listOf(trafficA, trafficB)) {
                            val keys = trafficThere + trafficElsewhere
                            awaitCurrent("$name: the traffic keys", bound - stopped.elapsedNow(), cache, truth, keys)
                        }
                        // The lost deletions: the same, with their own ttl.
                        val lostBound = long + mode.memory + 10.seconds
                        for (cache in listOf(lostA, lostB)) {
                            awaitCurrent("$name: the lost deletions expire", lostBound - lostAt.elapsedNow(), cache, truth, lost)
                        }
                        awaitSettled(name, listOf(a to eventsA, b to eventsB))
                        assertEvents(name, eventsA)
                        assertEvents(name, eventsB)
                    }
                }
            }
        }
    }

    @Test
    fun `an ordered failover loses no finished change`() {
        orderedFailover(remote())
        orderedFailover(tiered(localTtl = 5.seconds))
    }

    private fun orderedFailover(mode: Mode) {
        ClusterValkey.startWithReplicas(nodeTimeout = 3.seconds).use { cluster ->
            SeedForwarder(cluster.port).use { seed ->
                val name = mode.name
                val prefix = prefix()
                val truth = Truth()
                val old = cluster.victim(configured = false)
                val replica = cluster.replicaOf(old)
                val eventsA = Events()
                val eventsB = Events()
                mode.open(configThrough(seed), prefix, eventsA).use { a ->
                    mode.open(configThrough(seed), prefix, eventsB).use { b ->
                        val trafficA = mode.cacheOf(a, "traffic", truth, 20.seconds)
                        val trafficB = mode.cacheOf(b, "traffic", truth, 20.seconds)
                        val changedA = mode.cacheOf(a, "changed", truth, 10.minutes)
                        val changedB = mode.cacheOf(b, "changed", truth, 10.minutes)
                        val (trafficThere, trafficElsewhere) = cluster.keysFor(prefix, "traffic", old, 6, 4)
                        val (changedThere, changedElsewhere) = cluster.keysFor(prefix, "changed", old, 6, 3)
                        val changed = changedThere + changedElsewhere
                        runBlocking {
                            changed.forEach {
                                changedA.get(it)
                                changedB.get(it)
                            }
                        }
                        changed.forEach {
                            assertTrue(truth.value(it) in cluster.stored("$prefix:changed:$it"), "$name: $it is in Valkey")
                        }

                        val phase =
                            java.util.concurrent.atomic
                                .AtomicReference("before")
                        val finished = ConcurrentHashMap<String, AtomicInteger>()
                        val keys = trafficThere + trafficElsewhere
                        runBlocking {
                            val traffic =
                                traffic(trafficA, trafficB, truth, keys, trafficThere.toSet(), phase::get, finished)
                            awaitFinished(finished, "before", 10)

                            phase.set("during")
                            cluster.failover(replica)
                            // Changes made while the roles are being swapped.
                            val during =
                                async(Dispatchers.Default) {
                                    changed.mapIndexed { way, key -> changedA.change(truth, key, way) }
                                }
                            cluster.awaitPromoted(replica)
                            // A change may be refused here; its key is then retried, and awaited below.
                            during.await()
                            awaitCondition("$name: the old primary follows the new one") {
                                cluster.replicationInfo(old)["master_link_status"] == "up"
                            }
                            awaitFinished(finished, "during", 1)
                            phase.set("after")
                            awaitFinished(finished, "after", 10)
                            traffic.cancelAndJoin()
                        }
                        val stopped = TimeSource.Monotonic.markNow()
                        awaitSettled(name, listOf(a to eventsA, b to eventsB))

                        assertEquals("master", cluster.replicationInfo(replica)["role"], "$name: the failover happened")
                        assertEquals("slave", cluster.replicationInfo(old)["role"], "$name: the failover happened")
                        // An ordered failover loses nothing: what was changed is not in Valkey with its old value.
                        // A refused key is deleted by a retry (every 5 s). Far below the ttl of 10 minutes,
                        // so it is not expiry that makes this pass.
                        cluster.awaitNothingOld("$name: $eventsA", "$prefix:changed", truth, changed)
                        assertEquals(emptyList<String>(), stale(changedA, truth, changed), "$name: $eventsA")
                        awaitCurrent("$name: b reads the changes", mode.memory + 5.seconds, changedB, truth, changed)
                        // Keys that were read while they changed: the window of §3.3, at most ttl (+ localTtl).
                        val bound = 20.seconds + mode.memory + 10.seconds
                        for (cache in listOf(trafficA, trafficB)) {
                            awaitCurrent("$name: the traffic keys", bound - stopped.elapsedNow(), cache, truth, keys)
                        }
                        assertEvents(name, eventsA)
                        assertEvents(name, eventsB)
                    }
                }
            }
        }
    }

    @Test
    fun `a server that becomes a replica refuses the changes, which are deleted once it is a primary again`() {
        StandaloneValkey.start().use { valkey ->
            for (mode in listOf(remote(), tiered(localTtl = 10.minutes))) {
                val name = mode.name
                val prefix = prefix()
                val truth = Truth()
                val events = Events()
                mode.open(valkey.config(), prefix, events).use { caches ->
                    val texts = mode.cacheOf(caches, "texts", truth, 10.minutes)
                    val keys = listOf("invalidated", "put", "written")
                    runBlocking { keys.forEach { texts.get(it) } }

                    valkey.becomeReplica()
                    try {
                        assertTrue("role:slave" in valkey.cli("INFO", "replication"), "$name: the server is a replica")
                        truth.change("invalidated")
                        assertThrows<SmartCacheException> { runBlocking { texts.invalidate("invalidated") } }
                        assertThrows<SmartCacheException> { runBlocking { texts.put("put", truth.change("put")) } }
                        val result =
                            runBlocking {
                                texts.write("written") {
                                    truth.change("written")
                                    "done"
                                }
                            }
                        assertEquals("done", result, "$name: write returns the result of its block")
                        // The server still holds, and serves, every old value: only the library keeps it from the caller.
                        keys.forEach {
                            assertTrue("$it=v1;" in valkey.cli("GET", "$prefix:texts:$it"), "$name: $it is still old")
                        }
                        repeat(2) { assertEquals(emptyList<String>(), stale(texts, truth, keys), "$name: read ${it + 1}") }
                        awaitCondition("$name: the three refusals are reported: $events") { events.refused() == 3L }
                        assertEquals(3, events.refusals.last().waiting, "$name: $events")
                        assertEquals(0L, events.deleted(), "$name: $events")
                        assertEquals("RequestException", events.refusals.mapNotNull { it.reason }.last(), "$name: $events")
                    } finally {
                        valkey.becomePrimary()
                    }

                    // The retries run every 5 s.
                    awaitCondition("$name: the three keys are deleted: $events", timeout = 45.seconds) {
                        events.deleted() == 3L && events.refusals.last().waiting == 0
                    }
                    keys.forEach { assertEquals("", valkey.cli("GET", "$prefix:texts:$it"), "$name: $it is deleted") }
                    assertEquals(emptyList<String>(), stale(texts, truth, keys), name)
                    assertEquals(3L, events.refused(), "$name: $events")
                    assertEquals(emptyList<String>(), events.outages.toList(), "$name: a refusal is not an outage")
                    assertEvents(name, events)
                }
            }
        }
    }

    @Test
    fun `in tiered the notices are received again after a promotion`() {
        noticesAfter("kill") { cluster, primary, _ -> cluster.kill(primary) }
        noticesAfter("CLUSTER FAILOVER") { cluster, _, replica -> cluster.failover(replica) }
    }

    private fun noticesAfter(
        how: String,
        takeOver: (ClusterValkey, primary: Int, replica: Int) -> Unit,
    ) {
        ClusterValkey.startWithReplicas(nodeTimeout = 3.seconds).use { cluster ->
            SeedForwarder(cluster.port).use { seed ->
                // Longer than the test: an entry leaves the memory of b only because a notice or a recovery takes it out.
                val mode = tiered(localTtl = 10.minutes)
                val prefix = prefix()
                val truth = Truth()
                // The subscription lives on the primary of the slot of the channel: that is the node to take over.
                val primary = cluster.primaryOf("$prefix:inv")
                val replica = cluster.replicaOf(primary)
                val eventsA = Events()
                val eventsB = Events()
                mode.open(configThrough(seed), prefix, eventsA).use { a ->
                    mode.open(configThrough(seed), prefix, eventsB).use { b ->
                        val onA = mode.cacheOf(a, "texts", truth, 10.minutes)
                        val onB = mode.cacheOf(b, "texts", truth, 10.minutes)

                        /** Whether a change of [key] by a reaches the memory of b within [limit]. */
                        fun reaches(
                            key: String,
                            way: Int,
                            limit: Duration,
                        ): Boolean {
                            val before = runBlocking { onB.get(key) }
                            // With the source changed and the key gone from Valkey, only the memory of b has the old value.
                            truth.change(key)
                            cluster.cliOnNode(cluster.liveNodes().first(), "-c", "DEL", "$prefix:texts:$key")
                            // Not an assertion: the poll below would not catch it, and it has to try another key.
                            // The direct callers assert the result, so they still fail here.
                            if (runBlocking { onB.get(key) } != before) return false
                            runBlocking { onA.change(truth, key, way) }
                            return runCatching {
                                awaitCondition("$how: the notice of $key reaches b", limit) {
                                    runBlocking { onB.get(key) } == truth.value(key)
                                }
                            }.isSuccess
                        }

                        assertTrue(reaches("first", 0, 5.seconds), "$how: the notices work before")
                        assertEquals(
                            "2",
                            cluster.cliOnNode(primary, "PUBSUB", "NUMSUB", "$prefix:inv").lines().last(),
                            "$how: both subscriptions are on the primary on port $primary",
                        )

                        if (primary == cluster.port && how == "kill") seed.close()
                        takeOver(cluster, primary, replica)
                        cluster.awaitPromoted(replica)
                        awaitSettled(how, listOf(a to eventsA, b to eventsB))

                        // Measured: at most 7 s after a kill. A notice published before b subscribed again is lost (§3.3),
                        // so each attempt is a change of another key.
                        var attempt = 0
                        awaitCondition("$how: a notice reaches b again", timeout = 60.seconds) {
                            !b.isInOutage() && !a.isInOutage() && reaches("again$attempt", attempt++, 1.seconds)
                        }
                        awaitSettled(how, listOf(a to eventsA, b to eventsB))

                        // From here on every one arrives, and no recovery of b can be what empties its memory.
                        val outagesOfB = eventsB.outages.toList()
                        repeat(9) { assertTrue(reaches("after$it", it, 5.seconds), "$how: the notice of after$it: $eventsB") }
                        assertEquals(outagesOfB, eventsB.outages.toList(), "$how: b had no other outage meanwhile")
                        assertEvents(how, eventsA)
                        assertEvents(how, eventsB)
                    }
                }
            }
        }
    }
}
