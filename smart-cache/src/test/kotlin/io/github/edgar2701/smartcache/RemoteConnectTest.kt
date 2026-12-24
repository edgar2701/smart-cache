// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import kotlin.time.Duration.Companion.minutes

/** PLAN §2 "Arranque": with nothing listening, `remote` and `tiered` start in outage mode, and the password is nowhere. */
class RemoteConnectTest {
    private companion object {
        const val CREDENTIAL = "hunter2-secret"
    }

    // Bound to the address the client connects to: a wildcard bind can get a port where another process already
    // listens on 127.0.0.1, and that process would answer.
    private fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun config(cluster: Boolean = false) =
        ValkeyConfig
            .host("127.0.0.1")
            .withPort(freePort())
            .withPassword(CREDENTIAL)
            .withTls(false)
            .withCluster(cluster)

    private fun check(open: (CacheRuntime) -> SmartCaches) {
        val logger = CapturingLogger()
        val caches = open(CacheRuntime(logger = logger))
        try {
            assertTrue(caches.isInOutage())
            val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 1.minutes }
            assertEquals("loaded", runBlocking { texts.get("k") })
            assertEquals(1, logger.messages.count { it.startsWith("WARNING") }, logger.messages.toString())
            assertFalse(logger.text().contains(CREDENTIAL), logger.text())
        } finally {
            caches.close()
        }
    }

    @Test
    fun `remote starts in outage mode when nothing listens, without the password anywhere`() {
        check { SmartCaches.connectRemote(config(), "app", it) }
    }

    @Test
    fun `tiered starts in outage mode when nothing listens`() {
        check { SmartCaches.connectTiered(config(), "app", it) }
    }

    /** With a long timeout GLIDE gives up the connection before the request times out, with the error type of a refusal. */
    @Test
    fun `remote and tiered start in outage mode when nothing listens, also with a long request timeout`() {
        val long = Duration.ofSeconds(5)
        check { SmartCaches.connectRemote(config().withRequestTimeout(long), "app", it) }
        check { SmartCaches.connectTiered(config().withRequestTimeout(long), "app", it) }
    }

    @Test
    fun `a cluster starts in outage mode when no seed answers`() {
        check { SmartCaches.connectRemote(config(cluster = true), "app", it) }
    }
}
