// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Brief, "Pruebas": creation of `remote` caches (types, options, prefix), the codec built once, and `close()`. */
class RemoteCreationTest {
    @Test
    fun `a value type that is not supported is rejected when the cache is created`() =
        runTest {
            val caches = remoteCaches(InMemoryL2Store())

            val error =
                assertThrows<IllegalArgumentException> {
                    caches.cache<Long, Map<String, String>>("maps", source = { null }) { ttl = 1.minutes }
                }

            assertTrue(error.message!!.contains("@Serializable"), "the message explains the valid options: ${error.message}")
            // The name was not taken by the failed creation.
            caches.cache<Long, String>("maps", source = { null }) { ttl = 1.minutes }
            caches.close()
        }

    @Test
    fun `local mode still accepts any value class`() =
        runTest {
            val caches = localCaches()
            val maps = caches.cache<Long, Map<String, String>>("maps", source = { mapOf("a" to "b") }) { ttl = 1.minutes }
            assertEquals(mapOf("a" to "b"), maps.get(1))
            caches.close()
        }

    @Test
    fun `the codec is built once per cache, when it is created`() =
        runTest {
            var built = 0
            val caches =
                remoteCaches(InMemoryL2Store(), codecFactory = { type -> built++.let { valueCodecFor<Any>(type) } })
            assertEquals(0, built)

            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 1.minutes }
            assertEquals(1, built, "built at creation")
            repeat(5) { users.get(it.toLong()) }
            users.put(1, UserDto("1", "x"))
            users.invalidate(1)

            assertEquals(1, built, "not once per operation")
            caches.cache<Long, String>("texts", source = { null }) { ttl = 1.minutes }
            assertEquals(2, built, "one per cache")
            caches.close()
        }

    @Test
    fun `ttl is required and greater than zero`() =
        runTest {
            val caches = remoteCaches(InMemoryL2Store())
            assertRejected("ttl") { caches.cache<Long, String>("a", source = { null }) {} }
            assertRejected("ttl", "-77") { caches.cache<Long, String>("a", source = { null }) { ttl = (-77).seconds } }
            assertRejected("ttl") { caches.cache<Long, String>("a", source = { null }) { ttl = Duration.ZERO } }
            caches.close()
        }

    @Test
    fun `localTtl is rejected in remote`() =
        runTest {
            val caches = remoteCaches(InMemoryL2Store())
            assertRejected("localTtl", "13") {
                caches.cache<Long, String>("a", source = { null }) {
                    ttl = 1.minutes
                    localTtl = 13.seconds
                }
            }
            caches.close()
        }

    @Test
    fun `outageTtl is accepted when it is greater than zero and not above ttl, and rejected otherwise`() =
        runTest {
            val caches = remoteCaches(InMemoryL2Store())
            caches.cache<Long, String>("ok", source = { null }) {
                ttl = 1.minutes
                outageTtl = 10.seconds
            }
            caches.cache<Long, String>("equal", source = { null }) {
                ttl = 1.minutes
                outageTtl = 1.minutes
            }
            assertRejected("outageTtl") {
                caches.cache<Long, String>("zero", source = { null }) {
                    ttl = 1.minutes
                    outageTtl = Duration.ZERO
                }
            }
            assertRejected("outageTtl", "7200") {
                caches.cache<Long, String>("above", source = { null }) {
                    ttl = 1.minutes
                    outageTtl = 2.hours
                }
            }
            caches.close()
        }

    @Test
    fun `maxEntries and loadTimeout are accepted and validated`() =
        runTest {
            val caches = remoteCaches(InMemoryL2Store())
            caches.cache<Long, String>("ok", source = { null }) {
                ttl = 1.minutes
                maxEntries = 5
                loadTimeout = 3.seconds
            }
            assertRejected("maxEntries", "-4") {
                caches.cache<Long, String>("a", source = { null }) {
                    ttl = 1.minutes
                    maxEntries = -4
                }
            }
            assertRejected("loadTimeout", "-9") {
                caches.cache<Long, String>("b", source = { null }) {
                    ttl = 1.minutes
                    loadTimeout = (-9).seconds
                }
            }
            caches.close()
        }

    @Test
    fun `cache names are validated and a repeated name is rejected`() =
        runTest {
            val caches = remoteCaches(InMemoryL2Store())
            for (name in listOf("", "a b", "a:b", "x".repeat(65))) {
                assertThrows<IllegalArgumentException>(name) { caches.cache<Long, String>(name, source = { null }) { ttl = 1.minutes } }
            }
            caches.cache<Long, String>("users", source = { null }) { ttl = 1.minutes }
            assertThrows<IllegalArgumentException> { caches.cache<Long, String>("users", source = { null }) { ttl = 1.minutes } }
            caches.close()
        }

    @Test
    fun `remote rejects a prefix that does not match the pattern before connecting`() {
        val config = ValkeyConfig.host("127.0.0.1").withPort(1).withTls(false)
        for (prefix in listOf("", "a b", "a:b", "{app}", "x".repeat(65), "ñ")) {
            assertThrows<IllegalArgumentException>("prefix '$prefix'") { SmartCaches.remote(config, prefix) }
        }
    }

    @Test
    fun `close closes L2 once, later operations fail and write does not run its block`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 1.minutes }

            caches.close()
            caches.close()

            assertEquals(1, l2.closeCalls)
            assertThrows<IllegalStateException> { users.get(1) }
            assertThrowsSuspend<IllegalStateException> { users.get(1) }
            assertThrowsSuspend<IllegalStateException> { users.put(1, UserDto("1", "x")) }
            assertThrowsSuspend<IllegalStateException> { users.invalidate(1) }
            var ran = false
            assertThrowsSuspend<IllegalStateException> { users.write(1) { ran = true } }
            assertFalse(ran)
            assertNotNull(l2)
        }
}

private inline fun assertRejected(
    option: String,
    value: String? = null,
    block: () -> Unit,
) {
    val error = assertThrows<IllegalArgumentException> { block() }
    assertTrue(error.message!!.contains(option), "the message names $option: ${error.message}")
    if (value != null) assertFalse(error.message!!.contains(value), "the message holds the value: ${error.message}")
}
