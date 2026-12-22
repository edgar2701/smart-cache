// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCaches
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Brief task 5, "Pruebas" con Valkey real, standalone and cluster: two `tiered` instances see each other's changes
 * through pub/sub, and keep doing so after `CLIENT KILL TYPE pubsub`. Notices arrive on GLIDE's thread, so the tests
 * wait for their effect with bounded polls.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class TieredModeContract {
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

    private fun open(prefix: String): SmartCaches = SmartCaches.tiered(fixture.config(), prefix)

    /** Subscribers of [channel] in the whole server: `PUBSUB NUMSUB` is per node. */
    private fun subscribers(channel: String): Int =
        fixture.cliOnEveryNode("PUBSUB", "NUMSUB", channel).sumOf { output ->
            output
                .lines()
                .last { it.isNotBlank() }
                .trim()
                .toInt()
        }

    @Test
    fun `tiered returns once its subscription is active`() {
        val prefix = prefix()
        val caches = open(prefix)
        try {
            assertEquals(1, subscribers("$prefix:inv"), "subscribed before tiered returned")
        } finally {
            caches.close()
        }
        awaitCondition("close drops the subscription") { subscribers("$prefix:inv") == 0 }
    }

    @Test
    fun `invalidate, put and write in A reach the L1 of B`() {
        val prefix = prefix()
        val loads = AtomicInteger()
        val a = open(prefix)
        val b = open(prefix)
        try {
            val onA = a.cache<String, Item>("items", source = { Item(it, "v${loads.incrementAndGet()}") }) { ttl = 5.minutes }
            val onB = b.cache<String, Item>("items", source = { Item(it, "v${loads.incrementAndGet()}") }) { ttl = 5.minutes }

            assertEquals(Item("1", "v1"), runBlocking { onB.get("1") })
            assertEquals(Item("1", "v1"), runBlocking { onA.get("1") }, "A reads what B stored in L2")
            assertEquals(1L, b.localEntryCount("items"))

            runBlocking { onA.invalidate("1") }
            awaitCondition("the invalidate of A reaches B") { b.localEntryCount("items") == 0L }
            assertEquals(Item("1", "v2"), runBlocking { onB.get("1") }, "B asks the source again")

            runBlocking { onA.put("1", Item("1", "put")) }
            awaitCondition("the put of A reaches B") { b.localEntryCount("items") == 0L }
            assertEquals(Item("1", "put"), runBlocking { onB.get("1") })

            runBlocking { onA.write("1") { "saved" } }
            awaitCondition("the write of A reaches B") { b.localEntryCount("items") == 0L }
            assertEquals(Item("1", "v3"), runBlocking { onB.get("1") })
        } finally {
            a.close()
            b.close()
        }
    }

    @Test
    fun `notices keep arriving after CLIENT KILL TYPE pubsub`() {
        val prefix = prefix()
        val channel = "$prefix:inv"
        val loads = AtomicInteger()
        val a = open(prefix)
        val b = open(prefix)
        try {
            val onA = a.cache<String, Item>("items", source = { Item(it, "v${loads.incrementAndGet()}") }) { ttl = 5.minutes }
            val onB = b.cache<String, Item>("items", source = { Item(it, "v${loads.incrementAndGet()}") }) { ttl = 5.minutes }
            assertEquals(2, subscribers(channel))

            val killed = fixture.cliOnEveryNode("CLIENT", "KILL", "TYPE", "pubsub").sumOf { it.trim().toInt() }
            assertTrue(killed >= 2, "the connections of A and B were killed: $killed")

            // GLIDE reconnects and subscribes again by itself; notices sent in between can be lost (§3.3).
            awaitCondition("A and B are subscribed again", timeout = 60.seconds) { subscribers(channel) == 2 }
            awaitCondition("B reads through its reconnected client", timeout = 60.seconds) {
                runCatching { runBlocking { onB.get("1") } }.isSuccess && b.localEntryCount("items") == 1L
            }

            runBlocking { onA.invalidate("1") }
            awaitCondition("the invalidate of A reaches B after the kill") { b.localEntryCount("items") == 0L }
            val before = loads.get()
            runBlocking { onB.get("1") }
            assertEquals(before + 1, loads.get(), "B asks the source again")
        } finally {
            a.close()
            b.close()
        }
    }
}

class StandaloneTieredModeTest : TieredModeContract() {
    override fun startFixture(): ValkeyFixture = StandaloneValkey.start()
}

class ClusterTieredModeTest : TieredModeContract() {
    override fun startFixture(): ValkeyFixture = ClusterValkey.start()
}
