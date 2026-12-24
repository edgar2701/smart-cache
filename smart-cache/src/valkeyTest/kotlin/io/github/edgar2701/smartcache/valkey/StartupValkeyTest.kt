// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.CacheRuntime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

/**
 * PLAN §2 "Arranque", with the default request timeout and with one above the 2 s after which GLIDE gives up a
 * connection: a server that refuses the connection starts the outage mode, and one that refuses the password or the
 * user still makes the startup throw.
 */
class StartupValkeyTest {
    private val password = UUID.randomUUID().toString()

    private val timeouts = listOf(Duration.ofSeconds(1), Duration.ofSeconds(5))

    private val modes: List<Pair<String, (ValkeyConfig, CacheRuntime) -> SmartCaches>> =
        listOf(
            "remote" to { config, runtime -> SmartCaches.connectRemote(config, "app", runtime) },
            "tiered" to { config, runtime -> SmartCaches.connectTiered(config, "app", runtime) },
        )

    private fun awaitRecovered(caches: SmartCaches) = awaitCondition("the instance recovers") { !caches.isInOutage() }

    private fun assertStartupThrows(
        what: String,
        config: (Duration) -> ValkeyConfig,
    ) {
        for (timeout in timeouts) {
            for ((mode, open) in modes) {
                val error =
                    assertThrows(SmartCacheException::class.java, { open(config(timeout), CacheRuntime()).close() }) {
                        "$what, $mode, $timeout"
                    }
                assertFalse(password in error.message!!, error.message)
            }
        }
    }

    @Test
    fun `a wrong password or none makes the startup throw`() {
        StandaloneValkey.start(password = password).use { valkey ->
            val wrong = "wrong-$password"
            assertStartupThrows("wrong password") { valkey.config(password = wrong, requestTimeout = it) }
            assertStartupThrows("no password") {
                ValkeyConfig
                    .host("127.0.0.1")
                    .withPort(valkey.port)
                    .withTls(false)
                    .withRequestTimeout(it)
            }
        }
    }

    @Test
    fun `a user without the permissions to connect makes the startup throw`() {
        StandaloneValkey.start().use { valkey ->
            val all = listOf("+ping", "+info", "+get", "+set", "+del", "+publish", "+subscribe", "+unsubscribe")
            for (missing in listOf("+ping", "+info")) {
                val user = "without-${missing.drop(1)}"
                valkey.cli(
                    "ACL",
                    "SETUSER",
                    user,
                    "on",
                    ">$password",
                    "~app:*",
                    "resetchannels",
                    "&app:inv",
                    "-@all",
                    *(all - missing).toTypedArray(),
                )
                assertStartupThrows("without $missing") {
                    valkey.config(requestTimeout = it).withCredentials(user, password)
                }
            }
        }
    }

    /** The server is stopped with the client never connected: it has to connect later, and without false alarms. */
    @Test
    fun `a server that refuses the connection starts the outage mode, and the instance recovers`() {
        StandaloneValkey.start().use { valkey ->
            for (timeout in timeouts) {
                for ((mode, open) in modes) {
                    valkey.stop()
                    val logger = LinesLogger()
                    val caches = open(valkey.config(requestTimeout = timeout), CacheRuntime(logger = logger))
                    try {
                        assertTrue(caches.isInOutage(), "$mode, $timeout")
                        val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 1.minutes }
                        assertEquals("loaded", runBlocking { texts.get("k") })
                        // Long enough for one probe against the stopped server.
                        Thread.sleep(8_000)
                        assertEquals(1, logger.lines.count { it.startsWith("WARNING") }, "$mode, $timeout: ${logger.lines}")

                        valkey.restart()
                        awaitRecovered(caches)
                    } finally {
                        caches.close()
                    }
                }
            }
        }
    }
}
