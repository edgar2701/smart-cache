// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A value that cannot be encoded: its serializer throws, and the message of the throw holds the secret. */
@Serializable(with = BombSerializer::class)
internal class Bomb(
    val secret: String,
)

internal object BombSerializer : KSerializer<Bomb> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("Bomb")

    override fun serialize(
        encoder: Encoder,
        value: Bomb,
    ): Unit = throw IllegalStateException("cannot encode ${value.secret}")

    override fun deserialize(decoder: Decoder): Bomb = throw IllegalStateException("cannot decode")
}

/**
 * Brief, "Pruebas", con dobles (task 4): the load goes to L2 once, `NX` that finds another value, unreadable bytes,
 * a value that cannot be encoded, the exact key format; plus §3's `get` step by step.
 */
class RemoteLoadTest {
    @Test
    fun `loads once and the second read comes from L2 with no local memory`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val first = users.get(1)
            val second = users.get(1)

            assertEquals(UserDto("1", "name-1"), first)
            assertEquals(first, second)
            assertEquals(1, source.calls)
            assertEquals(
                listOf("GET app:users:1", "SET-NX app:users:1", "GET app:users:1"),
                l2.events,
                "every read goes to L2: there is no L1",
            )
            caches.close()
        }

    @Test
    fun `two instances over the same L2 share the data`() =
        runTest {
            val l2 = InMemoryL2Store()
            val a = remoteCaches(l2)
            val b = remoteCaches(l2)
            val source = CountingSource()
            val onA = a.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            val onB = b.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val fromA = onA.get(1)
            val fromB = onB.get(1)

            assertEquals(fromA, fromB)
            assertEquals(1, source.calls)
            a.close()
            b.close()
        }

    @Test
    fun `the value is stored in L2 with the ttl of the cache`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            users.get(1)

            val call = l2.setCalls.single()
            assertEquals(10.minutes, call.ttl)
            assertTrue(call.onlyIfAbsent, "a load stores with NX")
            caches.close()
        }

    @Test
    fun `NX that finds another value returns the loaded value and does not overwrite it`() =
        runTest {
            val l2 = InMemoryL2Store()
            // Another instance stores its own value while this one is asking the source.
            val checkpoints = Checkpoints(afterSource = { l2.seed("app:texts:k", "other".toByteArray()) })
            val caches = remoteCaches(l2, checkpoints = checkpoints)
            val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }

            val value = texts.get("k")

            assertEquals("loaded", value)
            assertEquals("other", l2.peek("app:texts:k")!!.decodeToString(), "the value of the other instance stays")
            assertFalse(l2.setCalls.single().written)
            assertEquals(listOf("GET app:texts:k", "SET-NX app:texts:k"), l2.events, "no re-read after the NX (§3)")
            caches.close()
        }

    @Test
    fun `unreadable bytes are reloaded and overwritten without NX`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.seed("app:texts:k", byteArrayOf(0xC3.toByte(), 0x28)) // invalid UTF-8
            val caches = remoteCaches(l2)
            var calls = 0
            val texts = caches.cache<String, String>("texts", source = { "loaded".also { calls++ } }) { ttl = 10.minutes }

            assertEquals("loaded", texts.get("k"))
            assertEquals("loaded", texts.get("k"))

            assertEquals(1, calls, "the second read finds the overwritten value")
            val call = l2.setCalls.single()
            assertFalse(call.onlyIfAbsent, "unreadable bytes are overwritten, not protected by NX")
            assertEquals("loaded", l2.peek("app:texts:k")!!.decodeToString())
            caches.close()
        }

    @Test
    fun `a value that cannot be encoded is returned without being stored and the log holds no value`() =
        runTest {
            val l2 = InMemoryL2Store()
            val logger = CapturingLogger()
            val caches = remoteCaches(l2, logger = logger)
            val bomb = Bomb("TOPSECRET-VALUE")
            var calls = 0
            val bombs = caches.cache<String, Bomb>("bombs", source = { bomb.also { calls++ } }) { ttl = 10.minutes }

            val value = bombs.get("k")

            assertSame(bomb, value)
            assertTrue(l2.setCalls.isEmpty(), "nothing is stored")
            assertTrue(l2.keys.isEmpty())
            assertTrue(logger.messages.any { it.startsWith("WARNING") }, "a warning in the log: ${logger.messages}")
            assertFalse(logger.text().contains("TOPSECRET"), logger.text())
            assertEquals(bomb, bombs.get("k"))
            assertEquals(2, calls, "it was not stored, so the source is asked again")
            caches.close()
        }

    @Test
    fun `the key in Valkey is prefix colon cache colon key, without braces`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2, prefix = "my-app.v2")
            val byLong = caches.cache<Long, String>("users", source = { "u" }) { ttl = 1.minutes }
            val composite =
                caches.cache<Pair<String, Int>, String>(
                    "orders",
                    key = { "${it.first}:${it.second}" },
                    source = { "o" },
                ) { ttl = 1.minutes }

            byLong.get(42)
            composite.get("acme" to 7)

            assertEquals(setOf("my-app.v2:users:42", "my-app.v2:orders:acme:7"), l2.keys)
            assertTrue(l2.keys.none { '{' in it || '}' in it })
            caches.close()
        }

    @Test
    fun `a null from the source is returned and not stored`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val source = CountingSource { null }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            assertNull(users.get(1))
            assertNull(users.get(1))

            assertEquals(2, source.calls)
            assertTrue(l2.setCalls.isEmpty())
            caches.close()
        }

    @Test
    fun `an invalidate during the load returns the value without storing it`() =
        runTest {
            val l2 = InMemoryL2Store()
            val gate = Gate()
            val caches = remoteCaches(l2, checkpoints = Checkpoints(afterSource = { gate.pass() }))
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            val loading = async { users.get(1) }
            gate.reached.await()
            users.invalidate(1)
            gate.release.complete(Unit)

            assertEquals(UserDto("1", "name-1"), loading.await(), "the waiter still gets the loaded value")
            assertTrue(l2.setCalls.isEmpty(), "the mark changed: nothing is stored")
            caches.close()
        }

    @Test
    fun `1000 simultaneous reads of one key make one L2 read and one load`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val release = CompletableDeferred<Unit>()
            val source = CountingSource { release.await().let { UserDto("1", "once") } }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val readers = List(1000) { async { users.get(1) } }
            runCurrent()
            release.complete(Unit)
            val values = readers.awaitAll()

            assertEquals(1, source.calls)
            assertEquals(1, l2.gets)
            assertTrue(values.all { it == UserDto("1", "once") })
            caches.close()
        }

    @Test
    fun `loadTimeout applies to the source and every waiter gets LoadTimeoutException and nothing is stored`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val source = CountingSource { awaitCancellation() }
            val users =
                caches.cache<Long, UserDto>("users", source = source::invoke) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }

            val waiters = List(3) { async { runCatching { users.get(1) } } }
            runCurrent()
            advanceTimeBy(5.seconds)
            runCurrent()
            val errors = waiters.awaitAll().map { it.exceptionOrNull() }

            assertTrue(errors.all { it is LoadTimeoutException }, "got $errors")
            assertTrue(errors.none { it is CancellationException })
            assertTrue(l2.setCalls.isEmpty())
            caches.close()
        }

    @Test
    fun `a late load after loadTimeout stores nothing`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val late = CompletableDeferred<Unit>()
            val answered = CompletableDeferred<Unit>()
            var calls = 0
            // A source that ignores cancellation and answers after the deadline (like a blocking JDBC call).
            val source: suspend (Long) -> UserDto? = {
                if (++calls == 1) {
                    try {
                        withContext(NonCancellable) { late.await() }
                    } catch (_: CancellationException) {
                        // The late answer below is what the test is about.
                    }
                    answered.complete(Unit)
                    UserDto("1", "late")
                } else {
                    UserDto("1", "second")
                }
            }
            val users =
                caches.cache<Long, UserDto>("users", source = source) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }

            val waiters = List(3) { async { runCatching { users.get(1) } } }
            runCurrent()
            advanceTimeBy(5.seconds)
            runCurrent()
            assertTrue(waiters.awaitAll().all { it.exceptionOrNull() is LoadTimeoutException })
            late.complete(Unit)
            answered.await()
            runCurrent()

            assertTrue(l2.setCalls.isEmpty(), "the late load stored its value: ${l2.events}")
            assertNull(l2.peek("app:users:1"))
            caches.close()
        }

    @Test
    fun `an L2 read that Valkey refuses falls back to the source and still tries to store`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.failAll(L2Op.GET, InMemoryL2Store.rejected())
            val logger = CapturingLogger()
            val caches = remoteCaches(l2, logger = logger)
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            assertEquals(UserDto("1", "name-1"), users.get(1))

            assertEquals(1, source.calls)
            assertTrue(logger.messages.any { it.startsWith("WARNING") }, "the failure is logged: ${logger.messages}")
            caches.close()
        }

    @Test
    fun `a store that Valkey refuses after a load returns the loaded value`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.failAll(L2Op.SET, InMemoryL2Store.rejected())
            val caches = remoteCaches(l2)
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            assertEquals(UserDto("1", "name-1"), users.get(1))

            assertEquals(1, source.calls)
            assertEquals(1, l2.events.count { it.startsWith("SET") }, "the store was tried")
            caches.close()
        }

    @Test
    fun `neither the logs nor the exceptions of a failing L2 hold keys, values or passwords`() =
        runTest {
            val l2 = InMemoryL2Store()
            val leak = IllegalStateException("password=hunter2 key=app:users:1 value=VALUE-SECRET")
            l2.failAll(L2Op.GET, leak)
            l2.failAll(L2Op.SET, leak)
            val logger = CapturingLogger()
            val caches = remoteCaches(l2, logger = logger)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            users.get(1)

            assertTrue(logger.messages.isNotEmpty())
            for (secret in listOf("hunter2", "app:users:1", "VALUE-SECRET", "name-1")) {
                assertFalse(logger.text().contains(secret), "the log holds '$secret': ${logger.text()}")
            }
            caches.close()
        }

    @Test
    fun `ByteArray values are not copied`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val blobs = caches.cache<String, ByteArray>("blobs", source = { null }) { ttl = 10.minutes }
            val written = byteArrayOf(1, 2, 3)
            val stored = byteArrayOf(9, 8, 7)

            blobs.put("w", written)
            l2.seed("app:blobs:r", stored)

            assertSame(written, l2.setCalls.single().value, "put hands the very array to L2")
            assertSame(stored, blobs.get("r"), "get returns the very array L2 gave")
            assertArrayEquals(byteArrayOf(1, 2, 3), l2.peek("app:blobs:w"))
            caches.close()
        }
}
