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
 * PLAN §2 "Arranque", with the default request timeout and with longer ones, around and above the 2 s after which
 * GLIDE gives up a connection by default: a server that refuses the connection or does not answer starts the outage
 * mode, and one that refuses the password or the user still makes the startup throw.
 */
class StartupValkeyTest {
    private val password = UUID.randomUUID().toString()

    private val timeouts = listOf(1L, 2L, 3L, 5L).map(Duration::ofSeconds)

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

    /** A paused container still accepts TCP connections and never answers. */
    @Test
    fun `a server that accepts the connection and does not answer starts the outage mode, and the instance recovers`() {
        StandaloneValkey.start().use { valkey ->
            for (timeout in timeouts) {
                for ((mode, open) in modes) {
                    valkey.pause()
                    val caches =
                        try {
                            open(valkey.config(requestTimeout = timeout), CacheRuntime())
                        } catch (failure: SmartCacheException) {
                            valkey.unpause()
                            throw AssertionError("$mode, $timeout: the startup threw", failure)
                        }
                    try {
                        assertTrue(caches.isInOutage(), "$mode, $timeout")
                        valkey.unpause()
                        awaitRecovered(caches)
                    } finally {
                        caches.close()
                    }
                }
            }
        }
    }

    @Test
    fun `a request timeout beyond what the client accepts still starts`() {
        StandaloneValkey.start().use { valkey ->
            for ((mode, open) in modes) {
                open(valkey.config(requestTimeout = Duration.ofDays(365)), CacheRuntime()).use { caches ->
                    assertFalse(caches.isInOutage(), mode)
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
