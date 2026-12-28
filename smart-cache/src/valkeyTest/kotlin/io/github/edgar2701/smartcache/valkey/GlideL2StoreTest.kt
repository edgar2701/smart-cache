// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.internal.GlideL2Store
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * With a real Valkey: write, read, `NX`, expiry and delete through the port that `remote` uses, on a
 * standalone server and on a cluster. Keys are unique per test: the server is shared by the class.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class GlideL2StoreContract {
    private lateinit var fixture: ValkeyFixture
    private lateinit var store: GlideL2Store

    internal abstract fun startFixture(): ValkeyFixture

    @BeforeAll
    fun connect() {
        fixture = startFixture()
        store = GlideL2Store.connect(fixture.config())
    }

    @AfterAll
    fun disconnect() {
        runCatching { runBlocking { store.close() } }
        if (::fixture.isInitialized) fixture.close()
    }

    private fun key(): String = "contract:${UUID.randomUUID()}"

    @Test
    fun `a value that was written is read back byte for byte`() =
        runBlocking {
            val key = key()
            val bytes = ByteArray(256) { it.toByte() } + ByteArray(1000) { (it * 31).toByte() }

            assertTrue(store.set(key, bytes, 1.minutes, onlyIfAbsent = false))

            assertArrayEquals(bytes, store.get(key))
        }

    @Test
    fun `a missing key reads as null`() =
        runBlocking {
            assertNull(store.get(key()))
        }

    @Test
    fun `NX writes the first time and does not overwrite the second`() =
        runBlocking {
            val key = key()

            assertTrue(store.set(key, "first".toByteArray(), 1.minutes, onlyIfAbsent = true))
            assertFalse(store.set(key, "second".toByteArray(), 1.minutes, onlyIfAbsent = true))

            assertEquals("first", store.get(key)!!.decodeToString())
        }

    @Test
    fun `without NX a value is overwritten`() =
        runBlocking {
            val key = key()
            store.set(key, "first".toByteArray(), 1.minutes, onlyIfAbsent = true)

            assertTrue(store.set(key, "second".toByteArray(), 1.minutes, onlyIfAbsent = false))

            assertEquals("second", store.get(key)!!.decodeToString())
        }

    @Test
    fun `a value expires after its ttl and NX can write again`() {
        val key = key()
        runBlocking { store.set(key, "short".toByteArray(), 2.seconds, onlyIfAbsent = true) }
        assertEquals("short", runBlocking { store.get(key) }!!.decodeToString(), "present right after the write")

        awaitCondition("the key $key expired") { runBlocking { store.get(key) } == null }

        assertTrue(runBlocking { store.set(key, "again".toByteArray(), 1.minutes, onlyIfAbsent = true) })
    }

    @Test
    fun `the SET of a load is written while its value is current, and not sent once it is not`() =
        runBlocking {
            val current = key()
            val changed = key()

            assertTrue(store.setLoaded(current, "v".toByteArray(), 1.minutes, onlyIfAbsent = true) { true })
            assertFalse(store.setLoaded(changed, "v".toByteArray(), 1.minutes, onlyIfAbsent = true) { false })

            assertEquals("v", store.get(current)!!.decodeToString())
            assertNull(store.get(changed), "a value that is no longer current is not handed to Valkey")
        }

    @Test
    fun `delete removes the value and deleting a missing key is not an error`() =
        runBlocking {
            val key = key()
            store.set(key, "x".toByteArray(), 1.minutes, onlyIfAbsent = false)

            store.delete(key)
            store.delete(key)

            assertNull(store.get(key))
        }

    @Test
    fun `many keys, spread over the slots of the cluster, work`() =
        runBlocking {
            val keys = List(60) { key() }
            keys.forEach { assertTrue(store.set(it, it.toByteArray(), 1.minutes, onlyIfAbsent = true)) }
            keys.forEach { assertEquals(it, store.get(it)!!.decodeToString()) }
            keys.forEach { store.delete(it) }
            keys.forEach { assertNull(store.get(it)) }
        }
}

class StandaloneGlideL2StoreTest : GlideL2StoreContract() {
    override fun startFixture(): ValkeyFixture = StandaloneValkey.start()
}

class ClusterGlideL2StoreTest : GlideL2StoreContract() {
    override fun startFixture(): ValkeyFixture = ClusterValkey.start()
}
