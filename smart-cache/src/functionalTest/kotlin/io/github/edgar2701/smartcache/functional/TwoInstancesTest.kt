// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.functional

import io.github.edgar2701.smartcache.functional.CacheName.LONG
import io.github.edgar2701.smartcache.functional.CacheName.SHORT
import io.github.edgar2701.smartcache.valkey.Docker
import io.github.edgar2701.smartcache.valkey.StandaloneValkey
import io.github.edgar2701.smartcache.valkey.awaitCondition
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The library as a service uses it (PLAN §7, task 6.1): two processes, A and B, a real Valkey and an external API. Every
 * test has its own server, processes and keys. What the memory of an instance holds is seen from outside, by whether a
 * read reaches Valkey or the API.
 */
class TwoInstancesTest {
    private val open = ArrayDeque<AutoCloseable>()
    private val prefix = "f-${UUID.randomUUID().toString().take(8)}"

    // First: if Docker is missing this throws, and nothing else is open yet.
    private val valkey = StandaloneValkey.start().also(open::addFirst)
    private val api = FakeApi().also(open::addFirst)

    /** Starts an instance and waits until it uses Valkey: on a slow machine it can start in outage mode, as §2 allows. */
    private fun start(id: String): Instance = Instance.start(id, valkey.port, prefix, api.url).also(open::addFirst).also(::awaitNormalMode)

    /** Closes everything, the last thing opened first, even if one fails. */
    @AfterEach
    fun closeEverything() {
        assertAll(open.map { resource -> { resource.close() } })
    }

    private fun newKey(): String = "k-${UUID.randomUUID()}"

    /** The text stored in Valkey, or an empty one. */
    private fun stored(
        cache: CacheName,
        key: String,
    ): String = valkey.cli("GET", "$prefix:${cache.path}:$key")

    /** GET commands that the server has run since it started. */
    private fun valkeyReads(): Long =
        valkey
            .cli("INFO", "commandstats")
            .lineSequence()
            .firstOrNull { it.startsWith("cmdstat_get:") }
            ?.substringAfter("calls=")
            ?.substringBefore(',')
            ?.toLong() ?: 0L

    /** Checks that [instance] answers [value] from its own memory: neither Valkey nor the API gets a read. */
    private fun assertInMemory(
        instance: Instance,
        cache: CacheName,
        key: String,
        value: String,
    ) {
        val before = valkeyReads() to api.reads(key)
        assertEquals(value, instance.read(cache, key))
        assertEquals(before, valkeyReads() to api.reads(key), "reads of (Valkey, API): ${instance.id} answers from its memory")
    }

    private fun awaitValue(
        instance: Instance,
        cache: CacheName,
        key: String,
        value: String,
    ) = awaitCondition("${instance.id} returns the new value") { instance.read(cache, key) == value }

    private fun awaitSubscribers(count: Int) =
        awaitCondition("$count instances are subscribed to the notices") {
            valkey.cli("PUBSUB", "NUMSUB", "$prefix:inv").lines().last() == "$count"
        }

    /** Only an instance in normal mode stores what it loads in Valkey. Each attempt needs a key it does not have. */
    private fun awaitNormalMode(instance: Instance) =
        awaitCondition("${instance.id} uses Valkey again") {
            val key = newKey()
            api[key] = "probe"
            instance.read(LONG, key)
            stored(LONG, key) == "probe"
        }

    @Test
    fun `1 - a cold read asks the API once, and then neither A nor B asks again`() {
        val a = start("A")
        val b = start("B")
        val key = newKey()
        api[key] = "v1"

        assertEquals("v1", a.read(LONG, key))
        assertEquals(1, api.reads(a, key))

        assertInMemory(a, LONG, key, "v1")
        val before = valkeyReads()
        assertEquals("v1", b.read(LONG, key))
        assertEquals(1, api.reads(key), "B finds the value in Valkey")
        // Also proves that the counter behind assertInMemory moves when an instance reads Valkey.
        assertEquals(before + 1, valkeyReads(), "B reads Valkey once")
    }

    @Test
    fun `2 - a write in A reaches the memory of B through the notice`() {
        val a = start("A")
        val b = start("B")
        val key = newKey()
        api[key] = "old"
        a.read(LONG, key)
        b.read(LONG, key)
        assertInMemory(a, LONG, key, "old")
        assertInMemory(b, LONG, key, "old")

        a.write(LONG, key, "new")

        assertEquals("new", api[key])
        assertEquals("new", a.read(LONG, key), "A reads its own write")
        awaitValue(b, LONG, key, "new")
    }

    @Test
    fun `3 - a burst of 200 reads of a missing key asks the API once per instance`() {
        val instances = listOf(start("A"), start("B"))
        val key = newKey()
        api[key] = "v1"
        api.hold(key)

        val answers = instances.flatMap { instance -> List(100) { instance.readAsync(LONG, key) } }
        instances.forEach { awaitCondition("the 100 reads of ${it.id} are waiting") { it.reading() == 100 } }
        // Both loads are past Valkey, which is still empty. Without this, A could store the value before B looks for it.
        instances.forEach { awaitCondition("${it.id} asked the API") { api.reads(it, key) >= 1 } }
        api.release(key)
        CompletableFuture.allOf(*answers.toTypedArray()).get(60, TimeUnit.SECONDS)

        assertEquals(List(200) { "v1" }, answers.map { it.join() })
        // Exactly one, not at most one: both loads reached the API before it answered.
        instances.forEach { assertEquals(1, api.reads(it, key), "reads of ${it.id}") }
    }

    @Test
    fun `4 and 5 - with Valkey down both keep answering, and once it is back both return what was written meanwhile`() {
        val a = start("A")
        val b = start("B")
        val expiring = newKey()
        val lasting = newKey()
        for ((cache, key) in listOf(SHORT to expiring, LONG to lasting)) {
            api[key] = "old"
            a.read(cache, key)
            b.read(cache, key)
        }
        assertInMemory(b, LONG, lasting, "old")

        // 4. Valkey down.
        val port = valkey.port
        valkey.stop()
        val onlyInMemory = listOf(a, b).associateWith { newKey() }
        onlyInMemory.forEach { (instance, key) ->
            api[key] = "v1"
            assertEquals("v1", instance.read(LONG, key), "${instance.id} serves a key it never had")
            instance.read(LONG, key)
            assertEquals(1, api.reads(instance, key), "${instance.id} keeps it in memory")
        }
        val readsOfB = api.reads(b, expiring)
        for ((cache, key) in listOf(SHORT to expiring, LONG to lasting)) {
            a.write(cache, key, "new")
            assertEquals("new", api[key])
            assertEquals("new", a.read(cache, key), "A reads its own write")
        }
        // B gets no notice: it may serve the old value until its memory expires, and then it asks the API.
        awaitValue(b, SHORT, expiring, "new")
        assertNotEquals(readsOfB, api.reads(b, expiring), "B asked the API")

        // 5. The old value is still in Valkey. It is checked on a port that A and B do not know, before A can delete it.
        valkey.restart(onPort = generateSequence { Docker.freePort() }.first { it != port })
        assertEquals("old", stored(LONG, lasting), "without the old value in Valkey the recovery would prove nothing")
        valkey.restart(onPort = port)
        // No read in B before the DEL of A: B could recover first, take the old value and miss the notice.
        awaitCondition("A recovers and deletes the key it wrote") { stored(LONG, lasting).isEmpty() }
        awaitValue(b, LONG, lasting, "new")
        assertEquals("new", a.read(LONG, lasting))

        awaitNormalMode(a)
        awaitNormalMode(b)
        // The recovery empties the memory. These keys never reached Valkey and nobody announces this change, so an
        // instance that kept its memory would answer "v1".
        onlyInMemory.forEach { (instance, key) ->
            api[key] = "v2"
            assertEquals("v2", instance.read(LONG, key), "${instance.id} emptied its memory on recovery")
        }

        // The notices work again.
        awaitSubscribers(2)
        a.read(LONG, lasting)
        assertInMemory(a, LONG, lasting, "new")
        b.write(LONG, lasting, "newer")
        awaitValue(a, LONG, lasting, "newer")
    }

    @Test
    fun `6 - A is killed, B goes on, and A comes back with the data of Valkey and the notices of B`() {
        val a = start("A")
        val b = start("B")
        val key = newKey()
        api[key] = "v1"
        a.read(LONG, key)
        b.read(LONG, key)

        a.kill()
        awaitSubscribers(1)
        assertEquals("v1", b.read(LONG, key))
        val other = newKey()
        api[other] = "v1"
        assertEquals("v1", b.read(LONG, other))
        b.write(LONG, other, "v2")
        assertEquals("v2", b.read(LONG, other))

        val again = start("A-again")
        assertEquals("v1", again.read(LONG, key))
        assertEquals("v2", again.read(LONG, other))
        assertEquals(0, api.reads(again, key) + api.reads(again, other), "it reads from Valkey, not from the API")
        assertInMemory(again, LONG, key, "v1")

        b.write(LONG, key, "v3")
        awaitValue(again, LONG, key, "v3")
    }
}
