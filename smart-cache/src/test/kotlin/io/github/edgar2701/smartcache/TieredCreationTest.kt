// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Brief task 5: options of `tiered`, its factory, `originId`, `close()`, and the store closed when building fails. */
class TieredCreationTest {
    private inline fun assertRejected(
        option: String,
        value: String,
        block: () -> Unit,
    ) {
        val error = assertThrows<IllegalArgumentException> { block() }
        assertTrue(error.message!!.contains(option), "the message names $option: ${error.message}")
        assertFalse(error.message!!.contains(value), "the message holds the value: ${error.message}")
    }

    @Test
    fun `localTtl and outageTtl are accepted when greater than zero and not above ttl, and rejected otherwise`() =
        runTest {
            val caches = tieredCaches(InMemoryL2Store(), InMemoryBusHub().bus())
            caches.cache<Long, String>("ok", source = { null }) {
                ttl = 1.minutes
                localTtl = 1.minutes
                outageTtl = 10.seconds
            }
            assertRejected("localTtl", "7200") {
                caches.cache<Long, String>("a", source = { null }) {
                    ttl = 1.minutes
                    localTtl = 2.hours
                }
            }
            assertRejected("localTtl", "-3") {
                caches.cache<Long, String>("b", source = { null }) {
                    ttl = 1.minutes
                    localTtl = (-3).seconds
                }
            }
            assertRejected("localTtl", "0") {
                caches.cache<Long, String>("c", source = { null }) {
                    ttl = 1.minutes
                    localTtl = Duration.ZERO
                }
            }
            assertRejected("outageTtl", "7200") {
                caches.cache<Long, String>("d", source = { null }) {
                    ttl = 1.minutes
                    outageTtl = 2.hours
                }
            }
            assertRejected("ttl", "-77") { caches.cache<Long, String>("e", source = { null }) { ttl = (-77).seconds } }
            caches.close()
        }

    @Test
    fun `a value type that is not supported is rejected when the cache is created`() =
        runTest {
            val caches = tieredCaches(InMemoryL2Store(), InMemoryBusHub().bus())
            assertThrows<IllegalArgumentException> {
                caches.cache<Long, Map<String, String>>("maps", source = { null }) { ttl = 1.minutes }
            }
            caches.close()
        }

    @Test
    fun `each SmartCaches has its own originId, a UUID`() =
        runTest {
            val hub = InMemoryBusHub()
            val a = SmartCaches(CacheRuntime(), InMemoryL2Store(), "app", bus = hub.bus())
            val b = SmartCaches(CacheRuntime(), InMemoryL2Store(), "app", bus = hub.bus())

            assertNotEquals(a.originId, b.originId)
            UUID.fromString(a.originId)
            UUID.fromString(b.originId)
            a.close()
            b.close()
        }

    @Test
    fun `close closes the bus and L2 once, clears L1, and later operations fail`() =
        runTest {
            val l2 = InMemoryL2Store()
            val bus = InMemoryBusHub().bus()
            val caches = tieredCaches(l2, bus)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 1.minutes }
            users.get(1)

            caches.close()
            caches.close()

            assertEquals(1, bus.closeCalls)
            assertEquals(1, l2.closeCalls)
            assertEquals(0L, caches.localEntryCount("users"))
            assertThrowsSuspend<IllegalStateException> { users.get(1) }
            var ran = false
            assertThrowsSuspend<IllegalStateException> { users.write(1) { ran = true } }
            assertFalse(ran)
        }

    @Test
    fun `tiered rejects a prefix that does not match the pattern before connecting`() {
        val config = ValkeyConfig.host("127.0.0.1").withPort(1).withTls(false)
        for (prefix in listOf("", "a b", "a:b", "{app}", "x".repeat(65))) {
            assertThrows<IllegalArgumentException>("prefix '$prefix'") { SmartCaches.tiered(config, prefix) }
        }
    }

    @Test
    fun `tiered starts in outage mode when nothing listens, without the password in the log`() {
        val password = CREDENTIAL
        // Bound to 127.0.0.1: see RemoteConnectTest.freePort.
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val config =
            ValkeyConfig
                .host("127.0.0.1")
                .withPort(port)
                .withPassword(password)
                .withTls(false)
        val logger = CapturingLogger()

        val caches = SmartCaches.connectTiered(config, "app", CacheRuntime(logger = logger))

        try {
            assertTrue(caches.isInOutage(), "PLAN §2 \"Arranque\": Valkey unavailable starts in outage mode")
            assertFalse(logger.text().contains(password), logger.text())
        } finally {
            caches.close()
        }
    }

    @Test
    fun `when building the SmartCaches fails after connecting, the store and the bus are closed`() {
        val l2 = InMemoryL2Store()
        val bus = InMemoryBusHub().bus()
        val failure = OutOfMemoryError("no thread")

        val thrown = assertThrows<OutOfMemoryError> { SmartCaches.buildOrClose(l2, bus) { throw failure } }

        assertSame(failure, thrown)
        assertEquals(1, l2.closeCalls)
        assertEquals(1, bus.closeCalls)
    }

    @Test
    fun `when building a remote SmartCaches fails after connecting, the store is closed`() {
        val l2 = InMemoryL2Store()
        val failure = IllegalStateException("boom")

        val thrown = assertThrows<IllegalStateException> { SmartCaches.buildOrClose(l2, null) { throw failure } }

        assertSame(failure, thrown)
        assertEquals(1, l2.closeCalls)
    }

    @Test
    fun `when building succeeds nothing is closed`() {
        val l2 = InMemoryL2Store()
        val bus = InMemoryBusHub().bus()

        val caches = SmartCaches.buildOrClose(l2, bus) { SmartCaches(CacheRuntime(), l2, "app", bus = bus) }

        assertEquals(0, l2.closeCalls)
        assertEquals(0, bus.closeCalls)
        caches.close()
    }

    private companion object {
        const val CREDENTIAL = "hunter2-secret"
    }
}
