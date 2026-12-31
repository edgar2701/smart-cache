// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.OutageEndedEvent
import io.github.edgar2701.smartcache.OutageStartedEvent
import io.github.edgar2701.smartcache.SmartCacheListener
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The events of the outage mode with a real Valkey that stops and starts, through the public factories. */
class OutageListenerValkeyTest {
    private class Events : SmartCacheListener {
        val calls = CopyOnWriteArrayList<String>()

        override fun onOutageStarted(event: OutageStartedEvent) {
            calls += "started atStartup=${event.atStartup}"
        }

        override fun onOutageEnded(event: OutageEndedEvent) {
            calls += "ended"
        }
    }

    private val modes: List<Pair<String, (ValkeyConfig, String, SmartCacheListener) -> SmartCaches>> =
        listOf(
            "remote" to { config, prefix, listener -> SmartCaches.remote(config, prefix, listener) },
            "tiered" to { config, prefix, listener -> SmartCaches.tiered(config, prefix, listener) },
        )

    private fun prefix(): String = "l-${UUID.randomUUID().toString().take(8)}"

    private fun StandaloneValkey.shortConfig() = config(requestTimeout = java.time.Duration.ofSeconds(1))

    private fun Events.awaitCalls(
        count: Int,
        mode: String,
    ) = awaitCondition("$mode: $count events, got $calls", timeout = 45.seconds) { calls.size >= count }

    @Test
    fun `a server that stops and starts is reported as a start and then an end`() {
        StandaloneValkey.start().use { valkey ->
            for ((mode, open) in modes) {
                val events = Events()
                open(valkey.shortConfig(), prefix(), events).use { caches ->
                    val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 1.minutes }
                    runBlocking { texts.get("before") }

                    valkey.stop()
                    runBlocking { texts.get("during") }
                    events.awaitCalls(1, mode)
                    valkey.restart()
                    events.awaitCalls(2, mode)

                    assertEquals(listOf("started atStartup=false", "ended"), events.calls, mode)
                }
            }
        }
    }

    @Test
    fun `a server that is not reachable at creation is reported with atStartup`() {
        StandaloneValkey.start().use { valkey ->
            for ((mode, open) in modes) {
                valkey.stop()
                val events = Events()
                open(valkey.shortConfig(), prefix(), events).use {
                    events.awaitCalls(1, mode)
                    assertEquals(listOf("started atStartup=true"), events.calls, mode)
                    valkey.restart()
                    events.awaitCalls(2, mode)
                    assertEquals(listOf("started atStartup=true", "ended"), events.calls, mode)
                }
            }
        }
    }
}
