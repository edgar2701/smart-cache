// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import glide.api.models.exceptions.TimeoutException
import io.github.edgar2701.smartcache.internal.L2Store
import io.github.edgar2701.smartcache.internal.L2StoreException
import io.github.edgar2701.smartcache.internal.OutageGate
import io.github.edgar2701.smartcache.internal.RequestLimiter
import io.github.edgar2701.smartcache.internal.awaitGlide
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.future.future
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** An order that was not sent because the instance was in outage mode while it waited for its turn. */
@OptIn(ExperimentalCoroutinesApi::class)
class OrderDeliveryTest {
    private fun refused() = L2StoreException("OutageMode", unavailable = true, refusedByOutage = true)

    private class Env(
        scope: TestScope,
        limited: Boolean = false,
    ) {
        val l2 = InMemoryL2Store()
        val hub = InMemoryBusHub()
        val logger = CapturingLogger()
        val caches = scope.tieredCaches(if (limited) LimitedL2Store(l2) else l2, hub.bus(), logger = logger)
        val users = caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) { ttl = 10.minutes }

        val warnings: List<String> get() = logger.messages.filter { it.startsWith("WARNING") }
    }

    /** The first [op] is refused for an outage that is already over when the caller hears of it. */
    private fun Env.refuseOnce(op: L2Op) {
        var refuse = true
        l2.hook = { called, _ ->
            if (called == op && refuse) {
                refuse = false
                throw L2StoreException("OutageMode", unavailable = true, refusedByOutage = true)
            }
        }
    }

    @Test
    fun `refused after the recovery, a delete is sent again and no outage starts`() =
        runTest {
            val env = Env(this)
            env.caches.use {
                env.users.get(1)
                env.refuseOnce(L2Op.DELETE)

                env.users.invalidate(1)

                assertNull(env.l2.peek("app:users:1"))
                assertFalse(env.caches.isInOutage())
                assertEquals(emptyList<String>(), env.warnings)
            }
        }

    @Test
    fun `refused after the recovery, a put is sent again and no outage starts`() =
        runTest {
            val env = Env(this)
            env.caches.use {
                env.refuseOnce(L2Op.SET)

                env.users.put(1, UserDto("1", "new"))

                assertTrue(env.l2.peek("app:users:1") != null)
                assertFalse(env.caches.isInOutage())
            }
        }

    @Test
    fun `refused after the recovery, the reads and writes of a load do not start an outage`() =
        runTest {
            for (op in listOf(L2Op.GET, L2Op.SET)) {
                val env = Env(this)
                env.caches.use {
                    env.refuseOnce(op)

                    env.users.get(1)

                    assertFalse(env.caches.isInOutage(), "$op")
                }
            }
        }

    @Test
    fun `refused after the recovery, a notice is sent again`() =
        runTest {
            val env = Env(this)
            env.caches.use {
                env.hub.publishFailure = refused()
                // The notice succeeds the second time.
                var attempts = 0
                env.l2.hook = { op, _ -> if (op == L2Op.DELETE) attempts = 0 }
                env.hub.onPublish = { if (++attempts == 2) env.hub.publishFailure = null }

                env.users.invalidate(1)

                assertEquals(2, env.hub.published.size)
                assertFalse(env.caches.isInOutage())
                assertEquals(emptyList<String>(), env.warnings)
            }
        }

    @Test
    fun `a notice refused during an outage leaves its key pending, without a line per key, and is sent on recovery`() =
        runTest {
            val env = Env(this)
            env.caches.use {
                // The outage starts while the notices wait: their DEL was answered, the notices are never sent.
                env.hub.publishFailure = refused()
                env.l2.afterOp = { op, _ -> if (op == L2Op.DELETE && !env.caches.isInOutage()) env.startOutage() }

                (1L..3L).forEach { env.users.invalidate(it) }
                assertEquals(3, env.caches.pendingCount())
                assertEquals(1, env.warnings.size, env.logger.text())

                env.hub.publishFailure = null
                env.l2.afterOp = { _, _ -> }
                env.l2.recover()
                val before = env.hub.published.size
                advanceTimeBy(5.seconds)
                runCurrent()

                assertFalse(env.caches.isInOutage())
                assertEquals(3, env.hub.published.size - before)
            }
        }

    @Test
    fun `a cancelled put whose SET gets no answer later does not bring its value back over an invalidation`() =
        runTest {
            val l2 = InMemoryL2Store()
            val answer = CompletableDeferred<Unit>()
            var held = false
            l2.hook = { op, _ ->
                if (op == L2Op.SET && !held) {
                    held = true
                    answer.await()
                    throw InMemoryL2Store.unavailable()
                }
            }
            var current = "v1"
            val caches = tieredCaches(l2, InMemoryBusHub().bus(), logger = CapturingLogger())
            val users = caches.cache<Long, UserDto>("users", source = { id -> UserDto("$id", current) }) { ttl = 10.minutes }
            caches.use {
                val put = async { users.put(1, UserDto("1", "v1")) }
                runCurrent()
                put.cancel()
                runCurrent()
                // The outage starts, the source changes and the key is invalidated.
                l2.failAll(L2Op.PROBE)
                l2.failAll(L2Op.GET)
                users.get(99)
                current = "v2"
                users.invalidate(1)
                assertEquals("v2", users.get(1)?.name)

                answer.complete(Unit)
                runCurrent()

                assertEquals("v2", users.get(1)?.name)
            }
        }

    @Test
    fun `an order that fails after its caller stopped waiting logs one warning with class names only`() =
        runTest {
            for ((thrown, name) in listOf<Pair<Throwable, String>>(
                InMemoryL2Store.rejected("RequestException") to "RequestException",
                AssertionError("app:users:1") to "AssertionError",
            )) {
                val env = Env(this)
                val answer = CompletableDeferred<Unit>()
                env.l2.hook = { op, _ ->
                    if (op == L2Op.DELETE) {
                        answer.await()
                        throw thrown
                    }
                }
                env.caches.use {
                    val invalidation = async { env.users.invalidate(1) }
                    runCurrent()
                    invalidation.cancel()
                    runCurrent()
                    assertEquals(emptyList<String>(), env.warnings)

                    answer.complete(Unit)
                    runCurrent()

                    assertEquals(1, env.warnings.size, env.logger.text())
                    assertTrue(name in env.warnings.single(), env.warnings.single())
                    assertFalse("users" in env.warnings.single(), env.warnings.single())
                }
            }
        }

    /** [inner] behind a [RequestLimiter], as `GlideL2Store` is: a failure without answer is a timeout of GLIDE. */
    private class LimitedL2Store(
        private val inner: InMemoryL2Store,
    ) : L2Store by inner {
        private val limiter = RequestLimiter()

        private suspend fun <T> send(
            writes: String?,
            order: suspend () -> T,
        ): T {
            val context = currentCoroutineContext().minusKey(Job)
            val reply =
                limiter.send(writes) {
                    CoroutineScope(context).future(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            order()
                        } catch (failure: L2StoreException) {
                            if (failure.unavailable) throw TimeoutException("no answer")
                            throw failure
                        }
                    }
                }
            return awaitGlide(reply, cluster = false) { true }
        }

        override suspend fun get(key: String): ByteArray? = send(null) { inner.get(key) }

        override suspend fun set(
            key: String,
            value: ByteArray,
            ttl: Duration,
            onlyIfAbsent: Boolean,
        ): Boolean = send(key.takeUnless { onlyIfAbsent }) { inner.set(key, value, ttl, onlyIfAbsent) }

        override suspend fun delete(key: String) = send(key) { inner.delete(key) }

        override fun follow(gate: OutageGate) {
            limiter.gate = gate
        }
    }

    /** Holds the first SET until [HeldSet.answer] completes, with its failure if it has one. */
    private class HeldSet(
        l2: InMemoryL2Store,
    ) {
        val answer = CompletableDeferred<Unit>()

        init {
            var held = false
            l2.hook = { op, _ ->
                if (op == L2Op.SET && !held) {
                    held = true
                    answer.await()
                }
            }
        }
    }

    private fun InMemoryL2Store.deletes(key: String): Int = events.count { it == "DEL $key" }

    @Test
    fun `the DEL of a key is not requested until its SET completes, and other keys do not wait`() =
        runTest {
            val env = Env(this, limited = true)
            val set = HeldSet(env.l2)
            env.caches.use {
                val put = async { env.users.put(1, UserDto("1", "old")) }
                runCurrent()
                put.cancel()
                val same = async { env.users.invalidate(1) }
                val other = async { env.users.invalidate(2) }
                runCurrent()

                assertTrue(other.isCompleted)
                assertFalse(same.isCompleted)
                assertEquals(0, env.l2.deletes("app:users:1"))

                set.answer.complete(Unit)
                runCurrent()

                assertTrue(same.isCompleted)
                assertEquals(1, env.l2.deletes("app:users:1"))
                assertNull(env.l2.peek("app:users:1"))
            }
        }

    @Test
    fun `a DEL that waited behind a SET without answer is not sent, and its key is pending`() =
        runTest {
            val env = Env(this, limited = true)
            val set = HeldSet(env.l2)
            env.caches.use {
                val put = async { env.users.put(1, UserDto("1", "old")) }
                runCurrent()
                val invalidation = async { env.users.invalidate(1) }
                runCurrent()
                env.l2.failAll(L2Op.PROBE)

                set.answer.completeExceptionally(InMemoryL2Store.unavailable())
                runCurrent()

                assertTrue(put.isCompleted && invalidation.isCompleted)
                assertEquals(0, env.l2.deletes("app:users:1"))
                assertEquals(1, env.caches.pendingCount())
            }
        }

    @Test
    fun `the recovery does not delete a key while its SET is uncompleted`() =
        runTest {
            val env = Env(this, limited = true)
            val set = HeldSet(env.l2)
            env.caches.use {
                val put = async { env.users.put(1, UserDto("1", "old")) }
                runCurrent()
                put.cancel()
                env.startOutage()
                env.users.invalidate(1)
                env.l2.recover()
                advanceTimeBy(5.seconds)
                runCurrent()
                assertEquals(0, env.l2.deletes("app:users:1"))

                set.answer.complete(Unit)
                runCurrent()

                assertEquals(1, env.l2.deletes("app:users:1"))
                assertNull(env.l2.peek("app:users:1"))
                assertFalse(env.caches.isInOutage())
            }
        }

    @Test
    fun `a notice that fails after close is reported as a lost notice, not as a change that was not sent`() =
        runTest {
            val env = Env(this)
            env.users.write(1) {
                env.caches.close()
                env.hub.publishFailure = InMemoryL2Store.unavailable()
            }

            assertEquals(1, env.l2.deletes("app:users:1"))
            // close() had already counted: without this line the lost notice would leave no trace.
            val warning = env.warnings.single()
            assertTrue("notice" in warning, warning)
            assertFalse("was not sent" in warning, warning)
        }

    @Test
    fun `notices that fail after close are logged once`() =
        runTest {
            val env = Env(this)
            env.users.write(1) {
                env.users.write(2) {
                    env.caches.close()
                    env.hub.publishFailure = InMemoryL2Store.unavailable()
                }
            }

            assertEquals(1, env.warnings.count { "notice" in it }, env.warnings.toString())
        }

    /** A read without answer, which starts the outage mode while the probe keeps failing. */
    private suspend fun Env.startOutage() {
        l2.failAll(L2Op.GET)
        l2.failAll(L2Op.PROBE)
        users.get(99)
    }
}
