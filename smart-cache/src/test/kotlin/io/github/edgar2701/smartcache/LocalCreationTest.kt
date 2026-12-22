// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Brief, "Pruebas": keys, invalid options and names, and `close()`. */
class LocalCreationTest {
    private data class TenantKey(
        val tenant: String,
        val id: Long,
    )

    private class Seen {
        val keys = CopyOnWriteArrayList<String>()
        val checkpoints = Checkpoints(afterMark = { keys += it })
    }

    @Test
    fun `String, Int, Long and UUID keys use toString`() =
        runTest {
            val seen = Seen()
            val caches = localCaches(seen.checkpoints)
            val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")

            val byString = caches.cache<String, String>("strings", source = { "s" }) { ttl = 1.minutes }
            val byInt = caches.cache<Int, String>("ints", source = { "i" }) { ttl = 1.minutes }
            val byLong = caches.cache<Long, String>("longs", source = { "l" }) { ttl = 1.minutes }
            val byUuid = caches.cache<UUID, String>("uuids", source = { "u" }) { ttl = 1.minutes }

            assertEquals("s", byString.get("abc"))
            assertEquals("i", byInt.get(42))
            assertEquals("l", byLong.get(9_000_000_000L))
            assertEquals("u", byUuid.get(uuid))
            assertEquals(listOf("abc", "42", "9000000000", uuid.toString()), seen.keys.toList())
            caches.close()
        }

    @Test
    fun `a composite key works with a key function`() =
        runTest {
            val seen = Seen()
            val caches = localCaches(seen.checkpoints)
            var loads = 0
            val users =
                caches.cache<TenantKey, String>(
                    "users",
                    key = { "${it.tenant}:${it.id}" },
                    source = { "user-${loads++}" },
                ) { ttl = 1.minutes }

            val acme = users.get(TenantKey("acme", 1))
            val other = users.get(TenantKey("other", 1))
            users.get(TenantKey("acme", 1))

            assertEquals(listOf("acme:1", "other:1"), seen.keys.toList())
            assertEquals(2, loads)
            assertFalse(acme == other)
            caches.close()
        }

    @Test
    fun `a key function can replace the default of a built-in type`() =
        runTest {
            val seen = Seen()
            val caches = localCaches(seen.checkpoints)
            val users = caches.cache<Long, String>("users", key = { "id-$it" }, source = { "v" }) { ttl = 1.minutes }

            users.get(5)

            assertEquals(listOf("id-5"), seen.keys.toList())
            caches.close()
        }

    @Test
    fun `a composite key without a key function is rejected when the cache is created`() =
        runTest {
            val caches = localCaches()

            val error =
                assertThrows<IllegalArgumentException> {
                    caches.cache<TenantKey, String>("users", source = { "v" }) { ttl = 1.minutes }
                }

            assertTrue(error.message!!.contains("key"), error.message)
            assertThrows<IllegalArgumentException> {
                caches.cache<Double, String>("doubles", source = { "v" }) { ttl = 1.minutes }
            }
            // The rejected creations left their names free.
            assertNotNull(caches.cache<TenantKey, String>("users", key = { it.tenant }, source = { "v" }) { ttl = 1.minutes })
            caches.close()
        }

    @Test
    fun `an empty key is rejected by every operation and the source is not called`() =
        runTest {
            val caches = localCaches()
            var calls = 0
            val users =
                caches.cache<String, String>("users", source = {
                    calls++
                    "v"
                }) { ttl = 1.minutes }
            val byFunction = caches.cache<Long, String>("byfn", key = { "" }, source = { "v" }) { ttl = 1.minutes }

            assertThrowsSuspend<IllegalArgumentException> { users.get("") }
            assertThrowsSuspend<IllegalArgumentException> { users.put("", "v") }
            assertThrowsSuspend<IllegalArgumentException> { users.invalidate("") }
            assertThrowsSuspend<IllegalArgumentException> { users.write("") { 1 } }
            assertThrowsSuspend<IllegalArgumentException> { byFunction.get(1) }
            assertEquals(0, calls)
            caches.close()
        }

    @Test
    fun `invalid options are rejected when the cache is created`() =
        runTest {
            val caches = localCaches()
            val invalid: List<Pair<String, (CacheOptionsBuilder) -> Unit>> =
                listOf(
                    "ttl is required" to { _ -> },
                    "ttl zero" to { o -> o.ttl = 0.seconds },
                    "ttl negative" to { o -> o.ttl = (-1).seconds },
                    "localTtl in local mode" to { o ->
                        o.ttl = 1.minutes
                        o.localTtl = 10.seconds
                    },
                    "outageTtl in local mode" to { o ->
                        o.ttl = 1.minutes
                        o.outageTtl = 10.seconds
                    },
                    "maxEntries zero" to { o ->
                        o.ttl = 1.minutes
                        o.maxEntries = 0
                    },
                    "maxEntries negative" to { o ->
                        o.ttl = 1.minutes
                        o.maxEntries = -5
                    },
                    "loadTimeout zero" to { o ->
                        o.ttl = 1.minutes
                        o.loadTimeout = 0.seconds
                    },
                    "loadTimeout negative" to { o ->
                        o.ttl = 1.minutes
                        o.loadTimeout = (-1).seconds
                    },
                )

            for ((label, configure) in invalid) {
                assertThrows<IllegalArgumentException>(label) {
                    caches.cache<Long, String>("c", source = { "v" }) { configure(this) }
                }
            }
            // None of the failures reserved the name.
            assertNotNull(caches.cache<Long, String>("c", source = { "v" }) { ttl = 1.minutes })
            caches.close()
        }

    @Test
    fun `defaults are 10000 entries and 30 seconds`() {
        val builder = CacheOptionsBuilder()

        assertEquals(10_000L, builder.maxEntries)
        assertEquals(30.seconds, builder.loadTimeout)
    }

    @Test
    fun `names outside the allowed pattern are rejected`() =
        runTest {
            val caches = localCaches()
            val invalid = listOf("", "a".repeat(65), "has space", "colon:name", "slash/name", "ñandú", "new\nline")

            for (name in invalid) {
                assertThrows<IllegalArgumentException>("name <$name>") {
                    caches.cache<Long, String>(name, source = { "v" }) { ttl = 1.minutes }
                }
            }
            for (name in listOf("a", "a".repeat(64), "Users_1.v-2")) {
                assertNotNull(caches.cache<Long, String>(name, source = { "v" }) { ttl = 1.minutes })
            }
            caches.close()
        }

    @Test
    fun `a repeated name is rejected`() =
        runTest {
            val caches = localCaches()
            caches.cache<Long, String>("users", source = { "v" }) { ttl = 1.minutes }

            assertThrows<IllegalArgumentException> {
                caches.cache<Long, String>("users", source = { "w" }) { ttl = 1.minutes }
            }
            caches.close()
        }

    @Test
    fun `the same name is free in another SmartCaches`() =
        runTest {
            val one = localCaches()
            val two = localCaches()

            one.cache<Long, String>("users", source = { "v" }) { ttl = 1.minutes }
            two.cache<Long, String>("users", source = { "v" }) { ttl = 1.minutes }

            one.close()
            two.close()
        }

    @Test
    fun `close can be repeated`() =
        runTest {
            val caches = localCaches()

            caches.close()
            caches.close()
        }

    @Test
    fun `every operation after close throws IllegalStateException and write does not run`() =
        runTest {
            val caches = localCaches()
            var calls = 0
            val users =
                caches.cache<Long, String>("users", source = {
                    calls++
                    "v"
                }) { ttl = 1.minutes }
            users.get(1)
            caches.close()
            var runs = 0

            assertThrowsSuspend<IllegalStateException> { users.get(1) }
            assertThrowsSuspend<IllegalStateException> { users.put(1, "x") }
            assertThrowsSuspend<IllegalStateException> { users.invalidate(1) }
            assertThrowsSuspend<IllegalStateException> {
                users.write(1) {
                    runs++
                }
            }
            assertThrows<IllegalStateException> {
                caches.cache<Long, String>("other", source = { "v" }) { ttl = 1.minutes }
            }
            assertEquals(0, runs)
            assertEquals(1, calls)
            assertEquals(0, caches.localEntryCount("users"))
        }

    @Test
    fun `close cancels the load in flight and its waiters get IllegalStateException`() =
        runTest {
            val caches = localCaches()
            val started = CompletableDeferred<Unit>()
            var cancelled = false
            val users =
                caches.cache<Long, String>("users", source = {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }) { ttl = 1.minutes }

            val waiter = async { runCatching { users.get(1) } }
            started.await()
            caches.close()
            runCurrent()

            assertTrue(waiter.await().exceptionOrNull() is IllegalStateException)
            assertTrue(cancelled, "the source was cancelled")
        }

    @Test
    fun `SmartCacheException can be built with only a message`() {
        // Task 7 repeats this from Java: the one-argument constructor has to exist in the bytecode.
        val constructor = SmartCacheException::class.java.getConstructor(String::class.java)

        assertEquals("message", constructor.newInstance("message").message)
    }

    @Test
    fun `local() builds a usable SmartCaches with the real clock`() {
        val caches = SmartCaches.local()

        caches.close()
    }
}
