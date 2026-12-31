// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.RefusedChangesEvent
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCacheListener
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The events of the refused changes with a real Valkey that refuses, through the public factories. */
class RefusedChangesValkeyTest {
    private class Events : SmartCacheListener {
        val events = CopyOnWriteArrayList<RefusedChangesEvent>()

        override fun onRefusedChanges(event: RefusedChangesEvent) {
            events += event
        }

        fun refused(): Long = events.sumOf { it.refused }

        fun deleted(): Long = events.sumOf { it.deleted }

        fun expired(): Long = events.sumOf { it.expired }

        override fun toString(): String =
            events.joinToString { "refused=${it.refused} deleted=${it.deleted} expired=${it.expired} waiting=${it.waiting}" }
    }

    private class Mode(
        val name: String,
        val open: (ValkeyConfig, String, SmartCacheListener) -> SmartCaches,
    )

    private val modes =
        listOf(
            Mode("remote") { config, prefix, listener -> SmartCaches.remote(config, prefix, listener) },
            Mode("tiered") { config, prefix, listener -> SmartCaches.tiered(config, prefix, listener) },
        )

    private fun prefix(): String = "rc-${UUID.randomUUID().toString().take(8)}"

    private fun SmartCaches.texts(life: Duration): SmartCache<String, String> = cache("texts", source = { "loaded" }) { ttl = life }

    private fun Events.assertFirst(mode: String) {
        awaitCondition("$mode: the refusal is reported, got $this") { refused() == 1L }
        val first = events.first()
        assertEquals("texts", first.cacheName, mode)
        assertEquals(1, first.waiting, mode)
        assertEquals("RequestException", first.reason, mode)
    }

    @Test
    fun `NOREPLICAS that is later removed gives refused and then deleted`() {
        StandaloneValkey.start().use { valkey ->
            for (mode in modes) {
                val events = Events()
                val prefix = prefix()
                mode.open(valkey.config(), prefix, events).use { caches ->
                    val texts = caches.texts(5.minutes)
                    runBlocking { texts.get("k") }
                    valkey.cli("CONFIG", "SET", "min-replicas-to-write", "1")
                    try {
                        assertThrows<SmartCacheException> { runBlocking { texts.invalidate("k") } }
                        events.assertFirst(mode.name)
                        assertEquals(0L, events.deleted(), mode.name)
                    } finally {
                        valkey.cli("CONFIG", "SET", "min-replicas-to-write", "0")
                    }

                    awaitCondition("${mode.name}: the retry is reported, got $events") { events.deleted() == 1L }

                    assertEquals(0, events.events.last().waiting, mode.name)
                    assertEquals(1L, events.refused(), mode.name)
                    assertEquals("", valkey.cli("GET", "$prefix:texts:k"), mode.name)
                }
            }
        }
    }

    /** The `ttl` is short: it passes before Valkey ever accepts the `DEL`, about 10 s after the refusal. */
    @Test
    fun `a user without permission for DEL gives refused and, when the ttl passes, expired`() {
        val admin = UUID.randomUUID().toString()
        val userCredential = UUID.randomUUID().toString()
        StandaloneValkey.start(password = admin).use { valkey ->
            valkey.cli("ACL", "SETUSER", "nodel", "on", ">$userCredential", "~*", "&*", "+@all", "-del")
            val config =
                ValkeyConfig
                    .host("127.0.0.1")
                    .withPort(valkey.port)
                    .withCredentials("nodel", userCredential)
                    .withTls(false)
            for (mode in modes) {
                val events = Events()
                mode.open(config, prefix(), events).use { caches ->
                    val texts = caches.texts(8.seconds)
                    runBlocking { texts.get("k") }

                    assertThrows<SmartCacheException> { runBlocking { texts.invalidate("k") } }
                    events.assertFirst(mode.name)

                    awaitCondition("${mode.name}: the expiry is reported, got $events") { events.expired() == 1L }

                    assertEquals(0L, events.deleted(), mode.name)
                    assertEquals(0, events.events.last().waiting, mode.name)
                    assertTrue(events.events.all { it.untracked == 0L }, "${mode.name}: $events")
                }
            }
        }
    }
}
