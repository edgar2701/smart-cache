// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.GlideConnection
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.L2StoreException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.minutes

/**
 * PLAN §2 "Startup", with the default request timeout and with longer ones, around and above the 2 s after which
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

    /**
     * Tells when a probe of the outage mode has failed and the instance has finished handling that failure, its line in
     * the log included. It is the dispatcher of the instance: the handling ends in the same dispatched task in which
     * `probe()` throws, so it is over once that task returns.
     */
    private class FailedProbe : CoroutineDispatcher() {
        private val threwHere = ThreadLocal<Boolean>()

        @Volatile var handled = false
            private set

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) = Dispatchers.Default.dispatch(
            context,
            Runnable {
                threwHere.set(false)
                block.run()
                if (threwHere.get()) handled = true
            },
        )

        fun watch(store: L2Store): L2Store =
            object : L2Store by store {
                override suspend fun probe() {
                    try {
                        store.probe()
                    } catch (failure: L2StoreException) {
                        threwHere.set(true)
                        throw failure
                    }
                }
            }
    }

    /** What `connectRemote` (no [channel]) and `connectTiered` do, with the probes of the outage mode watched. */
    private fun openWatched(
        config: ValkeyConfig,
        channel: String?,
        logger: System.Logger,
        probe: FailedProbe,
    ): SmartCaches {
        val runtime = CacheRuntime(logger = logger, dispatcher = probe)
        val opened = GlideConnection.open(config, channel, logger)
        return SmartCaches.buildOrClose(opened.store, opened.bus, runtime) {
            SmartCaches(runtime, probe.watch(opened.store), "app", bus = opened.bus, startDown = opened.down?.reason)
        }
    }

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
                for ((mode, channel) in listOf("remote" to null, "tiered" to "app:inv")) {
                    valkey.stop()
                    val logger = LinesLogger()
                    val probe = FailedProbe()
                    val caches = openWatched(valkey.config(requestTimeout = timeout), channel, logger, probe)
                    try {
                        assertTrue(caches.isInOutage(), "$mode, $timeout")
                        val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 1.minutes }
                        assertEquals("loaded", runBlocking { texts.get("k") })
                        awaitCondition("a probe against the stopped server fails, $mode, $timeout") { probe.handled }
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
