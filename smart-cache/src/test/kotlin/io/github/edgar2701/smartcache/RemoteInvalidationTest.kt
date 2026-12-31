// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.L2StoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/** With test doubles: `put`, `invalidate` and `write` in `remote` (§3: drop, L2, drop) and their failures. */
class RemoteInvalidationTest {
    private val secretFailure = IllegalStateException("password=hunter2 key=app:users:1 value=VALUE-SECRET")

    /** The text of [error], its causes and its suppressed errors. */
    private fun everything(error: Throwable): String =
        generateSequence(error) { it.cause }
            .flatMap { sequenceOf(it) + it.suppressed.asSequence() }
            .joinToString("\n") { "${it.javaClass.name}: ${it.message}" }

    private fun assertNoSecrets(error: Throwable) {
        for (secret in listOf("hunter2", "app:users:1", "VALUE-SECRET", "name-")) {
            assertFalse(everything(error).contains(secret), "'$secret' in: ${everything(error)}")
        }
    }

    @Test
    fun `put writes to L2 without NX and the next get reads it without the source`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            val put = UserDto("1", "put")

            users.put(1, put)

            assertEquals(listOf("SET app:users:1"), l2.events)
            assertEquals(10.minutes, l2.setCalls.single().ttl)
            assertEquals(put, users.get(1))
            assertEquals(0, source.calls)
            caches.close()
        }

    @Test
    fun `put replaces a value that is already in L2`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            users.get(1)
            users.put(1, UserDto("1", "put"))

            assertEquals(UserDto("1", "put"), users.get(1))
            caches.close()
        }

    @Test
    fun `a put while a load runs wins over the load, at every step of the load`() {
        for (step in listOf("afterMark", "afterSource", "beforeStore")) {
            runTest {
                val l2 = InMemoryL2Store()
                val gate = Gate()
                val checkpoints =
                    when (step) {
                        "afterMark" -> Checkpoints(afterMark = { gate.pass() })
                        "afterSource" -> Checkpoints(afterSource = { gate.pass() })
                        else -> Checkpoints(beforeStore = { gate.pass() })
                    }
                val caches = remoteCaches(l2, checkpoints = checkpoints)
                val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
                val put = UserDto("1", "put")

                val loading = async { users.get(1) }
                gate.reached.await()
                users.put(1, put)
                gate.release.complete(Unit)
                loading.await()

                assertEquals(put, users.get(1), step)
                caches.close()
            }
        }
    }

    @Test
    fun `put drops the load in flight again after writing to L2`() =
        runTest {
            val l2 = InMemoryL2Store()
            val gate = Gate()
            val caches = remoteCaches(l2, checkpoints = Checkpoints(afterSource = { gate.pass() }))
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            var loading: kotlinx.coroutines.Deferred<UserDto?>? = null
            // A load starts after the first drop of `put`, while its SET is running: only the second drop stops it.
            l2.hook = { op, _ ->
                if (op == L2Op.SET && loading == null) {
                    loading = async { users.get(1) }
                    gate.reached.await()
                }
            }

            users.put(1, UserDto("1", "put"))
            gate.release.complete(Unit)
            loading!!.await()

            assertTrue(l2.events.none { it.startsWith("SET-NX") }, "the load stored nothing: ${l2.events}")
            assertEquals("put", users.get(1)!!.name)
            caches.close()
        }

    @Test
    fun `invalidate deletes from L2`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            users.get(1)
            users.invalidate(1)
            assertNull(l2.peek("app:users:1"))
            users.get(1)

            assertEquals(2, source.calls)
            caches.close()
        }

    @Test
    fun `invalidate drops the load in flight again after the DEL`() =
        runTest {
            val l2 = InMemoryL2Store()
            val gate = Gate()
            val caches = remoteCaches(l2, checkpoints = Checkpoints(afterSource = { gate.pass() }))
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            var loading: kotlinx.coroutines.Deferred<UserDto?>? = null
            l2.hook = { op, _ ->
                if (op == L2Op.DELETE && loading == null) {
                    loading = async { users.get(1) }
                    gate.reached.await()
                }
            }

            users.invalidate(1)
            gate.release.complete(Unit)
            loading!!.await()

            assertTrue(l2.events.none { it.startsWith("SET-NX") }, "the late load must not write the old value: ${l2.events}")
            assertNull(l2.peek("app:users:1"))
            caches.close()
        }

    @Test
    fun `invalidate drops the load in flight before the DEL, not only after it`() =
        runTest {
            val l2 = InMemoryL2Store()
            val gate = Gate()
            val caches = remoteCaches(l2, checkpoints = Checkpoints(afterSource = { gate.pass() }))
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            val loading = async { users.get(1) }
            gate.reached.await()
            // The DEL has been applied; the load now checks its mark and stores, before `invalidate` drops the second time.
            var released = false
            l2.afterOp = { op, _ ->
                if (op == L2Op.DELETE && !released) {
                    released = true
                    gate.release.complete(Unit)
                    loading.await()
                }
            }

            users.invalidate(1)

            assertNull(l2.peek("app:users:1"), "the load stored the old value after the DEL: ${l2.events}")
            assertTrue(l2.events.none { it.startsWith("SET-NX") }, "the first drop changes the mark: ${l2.events}")
            caches.close()
        }

    @Test
    fun `put drops the load in flight before the SET, so a load over unreadable bytes cannot overwrite it`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.seed("app:texts:k", byteArrayOf(0xC3.toByte(), 0x28)) // invalid UTF-8: the load will SET without NX
            val gate = Gate()
            val caches = remoteCaches(l2, checkpoints = Checkpoints(afterSource = { gate.pass() }))
            val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }
            val loading = async { texts.get("k") }
            gate.reached.await()
            // put's SET has been applied; the load now checks its mark and, if it can, overwrites it (no NX).
            var released = false
            l2.afterOp = { op, _ ->
                if (op == L2Op.SET && !released) {
                    released = true
                    gate.release.complete(Unit)
                    loading.await()
                }
            }

            texts.put("k", "put")

            assertEquals("put", l2.peek("app:texts:k")!!.decodeToString(), "the load overwrote the put: ${l2.events}")
            assertEquals(1, l2.setCalls.size, "the load did not even try to store: ${l2.events}")
            caches.close()
        }

    /**
     * A load over unreadable bytes stores without NX. A `put` of the same instance that runs after the load checked its
     * mark and before it sent its SET is not overwritten: the mark is checked again before the SET is handed over, and
     * it is not sent.
     */
    @Test
    fun `regression - a put between the mark check and the SET of a load over unreadable bytes is not lost`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.seed("app:texts:k", byteArrayOf(0xC3.toByte(), 0x28)) // invalid UTF-8: the load will SET without NX
            val gate = Gate()
            val caches = remoteCaches(LimitedL2Store(l2), checkpoints = Checkpoints(beforeStore = { gate.pass() }))
            val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }

            val loading = async { texts.get("k") }
            gate.reached.await()
            texts.put("k", "put")
            gate.release.complete(Unit)

            assertEquals("loaded", loading.await())
            assertEquals("put", l2.peek("app:texts:k")!!.decodeToString(), "the load overwrote the put: ${l2.events}")
            assertEquals(listOf("SET app:texts:k"), l2.events.filter { it.startsWith("SET") }, "only the put's SET")
            assertEquals("put", texts.get("k"))
            caches.close()
        }

    /** The window between instances (§3.3): `remote` has no notices, so the mark of A does not hear of B's `put`. */
    @Test
    fun `regression - a put of another instance before the SET of a load over unreadable bytes is overwritten`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.seed("app:texts:k", byteArrayOf(0xC3.toByte(), 0x28))
            val gate = Gate()
            val a = remoteCaches(LimitedL2Store(l2), checkpoints = Checkpoints(beforeStore = { gate.pass() }))
            val b = remoteCaches(LimitedL2Store(l2))
            val onA = a.cache<String, String>("texts", source = { "loaded" }) { ttl = 10.minutes }
            val onB = b.cache<String, String>("texts", source = { "source of B" }) { ttl = 10.minutes }

            val loading = async { onA.get("k") }
            gate.reached.await()
            onB.put("k", "put")
            gate.release.complete(Unit)

            assertEquals("loaded", loading.await())
            assertEquals("loaded", l2.peek("app:texts:k")!!.decodeToString(), "the known window: the load's SET wins")
            assertEquals("loaded", onB.get("k"), "also the instance of the put reads it")
            a.close()
            b.close()
        }

    @Test
    fun `a read after an invalidate does not join the load that started before it`() =
        runTest {
            val l2 = InMemoryL2Store()
            val first = CompletableDeferred<Unit>()
            var call = 0
            val source =
                CountingSource {
                    when (++call) {
                        1 -> first.await().let { UserDto("1", "old") }
                        else -> UserDto("1", "new")
                    }
                }
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val before = async { users.get(1) }
            runCurrent()
            users.invalidate(1)
            val after = async { users.get(1) }
            runCurrent()

            assertEquals(2, source.calls)
            assertEquals(UserDto("1", "new"), after.await())
            first.complete(Unit)
            assertEquals(UserDto("1", "old"), before.await())
            caches.close()
        }

    @Test
    fun `put that fails in L2 throws SmartCacheException after trying and drops the load`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.failAll(L2Op.SET, secretFailure)
            val gate = Gate()
            val caches = remoteCaches(l2, checkpoints = Checkpoints(afterSource = { gate.pass() }))
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            val loading = async { runCatching { users.get(1) } }
            gate.reached.await()
            val error = assertThrowsSuspend<SmartCacheException> { users.put(1, UserDto("1", "name-1")) }
            gate.release.complete(Unit)
            loading.await()

            assertEquals(1, l2.events.count { it == "SET app:users:1" }, "the write was tried")
            assertNoSecrets(error)
            assertTrue(l2.events.none { it.startsWith("SET-NX") }, "the load in flight was dropped: ${l2.events}")
            caches.close()
        }

    @Test
    fun `put of a value that cannot be encoded throws SmartCacheException and does not touch L2`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val bombs = caches.cache<String, Bomb>("bombs", source = { null }) { ttl = 10.minutes }

            val error = assertThrowsSuspend<SmartCacheException> { bombs.put("k", Bomb("TOPSECRET-VALUE")) }

            assertTrue(l2.events.isEmpty())
            assertNull(error.cause, "the codec's own message holds the value")
            assertFalse(everything(error).contains("TOPSECRET"))
            caches.close()
        }

    @Test
    fun `invalidate that fails in L2 throws SmartCacheException after trying and drops the load`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.failAll(L2Op.DELETE, secretFailure)
            val gate = Gate()
            val caches = remoteCaches(l2, checkpoints = Checkpoints(afterSource = { gate.pass() }))
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            val loading = async { users.get(1) }
            gate.reached.await()
            val error = assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }
            gate.release.complete(Unit)
            loading.await()

            assertEquals(1, l2.events.count { it == "DEL app:users:1" }, "the DEL was tried")
            assertNoSecrets(error)
            assertTrue(l2.events.none { it.startsWith("SET-NX") }, "the load in flight was dropped: ${l2.events}")
            caches.close()
        }

    @Test
    fun `an L2StoreException shows only its reason`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.failAll(L2Op.DELETE, InMemoryL2Store.rejected("RequestException"))
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            val error = assertThrowsSuspend<SmartCacheException> { users.invalidate(1) }

            assertTrue(error.message!!.contains("RequestException"), error.message)
            assertNull(error.cause)
            caches.close()
        }

    @Test
    fun `write runs the block once, returns its result and deletes every key from L2`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            users.get(1)
            users.get(2)
            var runs = 0

            val result =
                users.write(1, 2) {
                    runs++
                    "saved"
                }

            assertEquals("saved", result)
            assertEquals(1, runs)
            assertNull(l2.peek("app:users:1"))
            assertNull(l2.peek("app:users:2"))
            assertEquals(listOf("DEL app:users:1", "DEL app:users:2"), l2.events.filter { it.startsWith("DEL") })
            caches.close()
        }

    @Test
    fun `write invalidates and rethrows the same error when the block fails`() =
        runTest {
            val l2 = InMemoryL2Store()
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            users.get(1)
            val failure = IllegalArgumentException("write failed")

            val thrown = assertThrowsSuspend<IllegalArgumentException> { users.write(1) { throw failure } }

            assertSame(failure, thrown)
            assertNull(l2.peek("app:users:1"))
            caches.close()
        }

    @Test
    fun `write invalidates inside NonCancellable when the block is cancelled`() =
        runTest {
            val l2 = InMemoryL2Store()
            // Suspends inside the DEL: it only finishes if the invalidation ignores the cancellation.
            l2.hook = { op, _ -> if (op == L2Op.DELETE) delay(10) }
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            users.get(1)

            val writing: Job = launch { users.write(1) { awaitCancellation() } }
            runCurrent()
            writing.cancel()
            writing.join()

            assertTrue(writing.isCancelled)
            assertNull(l2.peek("app:users:1"), "the key was deleted")
            caches.close()
        }

    @Test
    fun `write returns its result when the block succeeds and the invalidation is refused`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.failAll(L2Op.DELETE, secretFailure)
            val logger = CapturingLogger()
            val caches = remoteCaches(l2, logger = logger)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            assertEquals("saved", users.write(1) { "saved" })

            assertFalse("SECRET" in logger.text(), logger.text())
            caches.close()
        }

    @Test
    fun `write keeps the error of the block as primary and suppresses the invalidation error`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.failAll(L2Op.DELETE, secretFailure)
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }
            val failure = IllegalArgumentException("write failed")

            val thrown = assertThrowsSuspend<IllegalArgumentException> { users.write(1) { throw failure } }

            assertSame(failure, thrown)
            assertTrue(thrown.suppressed.single() is SmartCacheException)
            assertNoSecrets(thrown)
            assertTrue(l2.events.contains("DEL app:users:1"))
            caches.close()
        }

    @Test
    fun `a failing invalidation of one key does not stop the others in write`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.hook = { op, key -> if (op == L2Op.DELETE && key.endsWith(":1")) throw InMemoryL2Store.rejected() }
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            assertEquals("saved", users.write(1, 2) { "saved" })

            assertEquals(listOf("DEL app:users:1", "DEL app:users:2"), l2.events.filter { it.startsWith("DEL") })
            caches.close()
        }

    @Test
    fun `a cancellation of the caller in invalidate is not wrapped`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.hook = { op, _ -> if (op == L2Op.DELETE) awaitCancellation() }
            val caches = remoteCaches(l2)
            val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

            val running = async { runCatching { users.invalidate(1) } }
            runCurrent()
            running.cancel()
            val outcome = runCatching { running.await() }

            assertTrue(outcome.exceptionOrNull() is CancellationException)
            caches.close()
        }
}
