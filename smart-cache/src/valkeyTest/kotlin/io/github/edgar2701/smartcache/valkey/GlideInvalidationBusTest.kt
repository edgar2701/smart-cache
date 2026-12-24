// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.internal.GlideInvalidationBus
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

/**
 * Evidence for how `tiered` uses the client: with GLIDE 2.6.0 ONE client (RESP3) is subscribed, gets the messages through its callback
 * (no polling) and still runs ordinary commands, and `connect` returns only once the subscription is active.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class GlideInvalidationBusContract {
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

    private fun channel(): String = "t-${UUID.randomUUID().toString().take(8)}:inv"

    @Test
    fun `one client is subscribed, gets messages by callback and still runs commands`() {
        val channel = channel()
        val connection = GlideInvalidationBus.connect(fixture.config(), channel)
        val received = LinkedBlockingQueue<String>()
        connection.bus.listen { received.add(it) }
        try {
            // Published once, by someone else, right after connect returned: it only arrives if the subscription is active.
            fixture.cli("PUBLISH", channel, "from-another-client")
            assertEquals("from-another-client", received.poll(WAIT_SECONDS, TimeUnit.SECONDS))

            val key = "$channel:k"
            val bytes = ByteArray(64) { it.toByte() }
            runBlocking {
                connection.store.set(key, bytes, 1.minutes, onlyIfAbsent = false)
                assertArrayEquals(bytes, connection.store.get(key), "the subscribed client runs commands")
                connection.bus.publish("origin\ncache\nkey\nwith newline")
            }
            assertEquals("origin\ncache\nkey\nwith newline", received.poll(WAIT_SECONDS, TimeUnit.SECONDS))
            runBlocking {
                connection.store.delete(key)
                assertNull(connection.store.get(key))
            }
        } finally {
            runBlocking { connection.bus.close() }
            runBlocking { connection.store.close() }
        }
    }

    private companion object {
        const val WAIT_SECONDS = 10L
    }
}

class StandaloneGlideInvalidationBusTest : GlideInvalidationBusContract() {
    override fun startFixture(): ValkeyFixture = StandaloneValkey.start()
}

class ClusterGlideInvalidationBusTest : GlideInvalidationBusContract() {
    override fun startFixture(): ValkeyFixture = ClusterValkey.start()
}
