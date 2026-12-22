// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.internal.CacheRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Brief, "Pruebas": loads, single flight, `null` and errors, `loadTimeout`, waiter cancellation, `ttl`, `maxEntries`. */
class LocalLoadTest {
    @Test
    fun `get without data asks the source and the next get does not`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val first = users.get(1)
            val second = users.get(1)

            assertEquals(UserDto("1", "name-1"), first)
            assertSame(first, second)
            assertEquals(1, source.calls)
            caches.close()
        }

    @Test
    fun `1000 simultaneous reads of one key make a single load`() =
        runTest {
            val caches = localCaches()
            val gate = CompletableDeferred<Unit>()
            val source = CountingSource { gate.await().let { UserDto("7", "seven") } }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val readers = List(1000) { async { users.get(7) } }
            runCurrent()
            gate.complete(Unit)
            val results = readers.awaitAll()

            assertEquals(1, source.calls)
            assertEquals(1000, results.size)
            assertTrue(results.all { it === results[0] })
            caches.close()
        }

    @Test
    fun `loads of different keys do not share a flight`() =
        runTest {
            val caches = localCaches()
            val gate = CompletableDeferred<Unit>()
            val source = CountingSource { gate.await().let { key -> UserDto(key.toString(), "n") } }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val readers = listOf(async { users.get(1) }, async { users.get(2) })
            runCurrent()
            gate.complete(Unit)
            readers.awaitAll()

            assertEquals(2, source.calls)
            caches.close()
        }

    @Test
    fun `null from the source is returned and not stored`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource { null }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            assertNull(users.get(1))
            assertNull(users.get(1))

            assertEquals(2, source.calls)
            assertEquals(0, caches.localEntryCount("users"))
            caches.close()
        }

    @Test
    fun `a source error reaches every waiter unwrapped and is not stored`() =
        runTest {
            val caches = localCaches()
            val failure = IllegalStateException("source down")
            val gate = CompletableDeferred<Unit>()
            var failing = true
            val source =
                CountingSource {
                    gate.await()
                    if (failing) throw failure
                    UserDto("1", "ok")
                }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val waiters = List(3) { async { runCatching { users.get(1) } } }
            runCurrent()
            gate.complete(Unit)
            val errors = waiters.awaitAll().map { it.exceptionOrNull() }

            assertTrue(errors.all { it === failure })
            assertEquals(1, source.calls)

            failing = false
            assertEquals(UserDto("1", "ok"), users.get(1))
            assertEquals(2, source.calls)
            caches.close()
        }

    @Test
    fun `a withTimeout that expires inside the source reaches every waiter wrapped in SmartCacheException`() =
        runTest {
            val caches = localCaches()
            var hang = true
            val source =
                CountingSource {
                    if (hang) withTimeout(1.milliseconds) { awaitCancellation() } else UserDto("1", "ok")
                }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val waiters = List(3) { async { runCatching { users.get(1) } } }
            val errors = waiters.awaitAll().map { it.exceptionOrNull() }

            assertSourceCancellationWrapped(errors)
            assertTrue(errors.first()?.cause is TimeoutCancellationException, "got ${errors.first()?.cause}")
            assertEquals(1, source.calls)

            hang = false
            assertEquals(UserDto("1", "ok"), users.get(1), "the key is free and nothing was stored")
            assertEquals(2, source.calls)
            caches.close()
        }

    @Test
    fun `a CancellationException thrown by the source reaches every waiter wrapped in SmartCacheException`() =
        runTest {
            val caches = localCaches()
            val thrown = CancellationException("x")
            val gate = CompletableDeferred<Unit>()
            var failing = true
            val source =
                CountingSource {
                    gate.await()
                    if (failing) throw thrown
                    UserDto("1", "ok")
                }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val waiters = List(3) { async { runCatching { users.get(1) } } }
            runCurrent()
            gate.complete(Unit)
            val errors = waiters.awaitAll().map { it.exceptionOrNull() }

            assertSourceCancellationWrapped(errors)
            assertSame(thrown, errors.first()?.cause)
            assertEquals(1, source.calls)

            failing = false
            assertEquals(UserDto("1", "ok"), users.get(1), "the key is free and nothing was stored")
            assertEquals(2, source.calls)
            caches.close()
        }

    /** Every waiter got the same [SmartCacheException], none a cancellation, and its message names no key or value. */
    private fun assertSourceCancellationWrapped(errors: List<Throwable?>) {
        assertTrue(errors.size >= 2)
        assertTrue(errors.none { it is CancellationException }, "got $errors")
        assertTrue(errors.all { it is SmartCacheException && it !is LoadTimeoutException }, "got $errors")
        assertTrue(errors.all { it === errors.first() }, "every waiter gets the same instance")
        assertEquals(SOURCE_CANCELLED_MESSAGE, errors.first()?.message, "the message is fixed, without key or value")
    }

    @Test
    fun `a source that cancels its own load and throws reaches every waiter wrapped in SmartCacheException`() =
        runTest {
            val caches = localCaches()
            val thrown = CancellationException("self")
            val gate = CompletableDeferred<Unit>()
            var failing = true
            val source =
                CountingSource {
                    gate.await()
                    if (failing) {
                        // The load's own job, not the caller's: neither close() nor loadTimeout cancelled it.
                        currentCoroutineContext().job.cancel()
                        throw thrown
                    }
                    UserDto("1", "ok")
                }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val waiters = List(3) { async { runCatching { users.get(1) } } }
            runCurrent()
            gate.complete(Unit)
            val errors = waiters.awaitAll().map { it.exceptionOrNull() }

            assertSourceCancellationWrapped(errors)
            assertSame(thrown, errors.first()?.cause)
            assertEquals(1, source.calls)
            assertEquals(0, caches.loadsInFlight("users"), "the key is free")

            failing = false
            assertEquals(UserDto("1", "ok"), users.get(1), "nothing was stored: the source is asked again")
            assertEquals(2, source.calls)
            caches.close()
        }

    @Test
    fun `loadTimeout gives every waiter a LoadTimeoutException and frees the key`() =
        runTest {
            val caches = localCaches()
            var hang = true
            val source = CountingSource { if (hang) awaitCancellation() else UserDto("1", "late") }
            val users =
                caches.cache<Long, UserDto>("users", source = source::invoke) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }

            val waiters = List(3) { async { runCatching { users.get(1) } } }
            runCurrent()
            advanceTimeBy(4.seconds)
            runCurrent()
            assertTrue(waiters.none { it.isCompleted }, "nobody gets an answer before loadTimeout")
            advanceTimeBy(1.seconds)
            runCurrent()
            val errors = waiters.awaitAll().map { it.exceptionOrNull() }

            assertTrue(errors.all { it is LoadTimeoutException }, "got $errors")
            assertTrue(errors.none { it is CancellationException })
            assertEquals(1, source.calls)

            hang = false
            assertEquals(UserDto("1", "late"), users.get(1))
            assertEquals(2, source.calls)
            caches.close()
        }

    @Test
    fun `loadTimeout frees the key even when the source blocks a thread`() =
        runTest {
            val caches = localCaches()
            val release = CountDownLatch(1)
            val lateFinished = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            val source: suspend (Long) -> UserDto? = {
                when (calls.incrementAndGet()) {
                    // A blocking call that cannot be interrupted, e.g. JDBC. It ignores cancellation and answers late.
                    1 -> {
                        try {
                            withContext(Dispatchers.IO) { release.await() }
                        } catch (ignored: CancellationException) {
                            // The late answer below is what the test is about.
                        }
                        lateFinished.complete(Unit)
                        UserDto("1", "late")
                    }

                    else -> {
                        UserDto("1", "second")
                    }
                }
            }
            val users =
                caches.cache<Long, UserDto>("users", source = source) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }
            try {
                val waiters = List(3) { async { runCatching { users.get(1) } } }
                runCurrent()
                advanceTimeBy(5.seconds)
                runCurrent()

                assertTrue(waiters.all { it.isCompleted }, "the waiters were released while the source is still blocked")
                assertTrue(waiters.all { it.await().exceptionOrNull() is LoadTimeoutException })
                assertEquals(UserDto("1", "second"), users.get(1), "the key is free: a new load started")
                assertEquals(2, calls.get())
                release.countDown()
                lateFinished.await()
                runCurrent()

                assertEquals(UserDto("1", "second"), users.get(1), "the late answer was not stored")
                assertEquals(2, calls.get())
            } finally {
                release.countDown()
                caches.close()
            }
        }

    @Test
    fun `loadTimeout releases the waiters even when blocked sources occupy every thread of the load dispatcher`() =
        runTest {
            val loadThread = Executors.newSingleThreadExecutor { Thread(it, "blocked-load").apply { isDaemon = true } }
            val loadDispatcher = loadThread.asCoroutineDispatcher()
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val calls = AtomicInteger()
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val caches =
                SmartCaches(
                    CacheRuntime(
                        ticker = Ticker { testScheduler.currentTime * 1_000_000L },
                        dispatcher = loadDispatcher,
                        executor = Executor { it.run() },
                        // The deadline runs on virtual time and on another dispatcher than the loads.
                        timerDispatcher = testDispatcher,
                    ),
                )
            val users =
                caches.cache<Long, UserDto>(
                    "users",
                    source = {
                        // Blocks the only thread of the load dispatcher: the coroutine cannot even be cancelled.
                        calls.incrementAndGet()
                        started.countDown()
                        release.await(SAFETY_SECONDS, TimeUnit.SECONDS)
                        UserDto("1", "late")
                    },
                ) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }
            try {
                val waiters = List(3) { async { runCatching { users.get(1) } } }
                runCurrent()
                assertTrue(started.await(SAFETY_SECONDS, TimeUnit.SECONDS), "the source is blocking the load thread")

                advanceTimeBy(5.seconds)
                runCurrent()

                assertTrue(waiters.all { it.isCompleted }, "the waiters were released while the load thread is blocked")
                assertTrue(waiters.all { it.await().exceptionOrNull() is LoadTimeoutException })

                // Nothing is left in flight for the key: a new `get` would start its own load.
                assertEquals(0, caches.loadsInFlight("users"))
                assertEquals(1, calls.get())
            } finally {
                release.countDown()
                caches.close()
                loadThread.shutdownNow()
            }
        }

    @Test
    fun `cancelling one waiter affects neither the others nor the load`() =
        runTest {
            val caches = localCaches()
            val gate = CompletableDeferred<Unit>()
            val source = CountingSource { gate.await().let { UserDto("1", "one") } }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val cancelled = async { users.get(1) }
            val survivor = async { users.get(1) }
            runCurrent()
            cancelled.cancel()
            runCurrent()
            gate.complete(Unit)

            assertEquals(UserDto("1", "one"), survivor.await())
            assertTrue(cancelled.isCancelled)
            val own = runCatching { cancelled.await() }.exceptionOrNull()
            assertTrue(own is CancellationException && own !is SmartCacheException, "got $own")
            assertTrue(own?.cause !is SmartCacheException, "the caller's own cancellation is not wrapped")
            assertEquals(1, source.calls)
            caches.close()
        }

    @Test
    fun `the load finishes and stores even when every waiter was cancelled`() =
        runTest {
            val caches = localCaches()
            val gate = CompletableDeferred<Unit>()
            val source = CountingSource { gate.await().let { UserDto("1", "one") } }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val waiter = async { users.get(1) }
            runCurrent()
            waiter.cancel()
            runCurrent()
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(UserDto("1", "one"), users.get(1))
            assertEquals(1, source.calls)
            caches.close()
        }

    @Test
    fun `an entry expires when ttl is reached and not before`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            users.get(1)
            advanceTimeBy(10.minutes - 1.milliseconds)
            users.get(1)
            assertEquals(1, source.calls, "still cached one millisecond before ttl")

            advanceTimeBy(1.milliseconds)
            users.get(1)
            assertEquals(2, source.calls, "expired exactly at ttl")
            caches.close()
        }

    @Test
    fun `a put entry also expires at ttl`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 1.minutes }

            users.put(1, UserDto("1", "put"))
            advanceTimeBy(1.minutes - 1.milliseconds)
            assertEquals(UserDto("1", "put"), users.get(1))
            advanceTimeBy(1.milliseconds)
            assertEquals(UserDto("1", "name-1"), users.get(1))
            assertEquals(1, source.calls)
            caches.close()
        }

    @Test
    fun `maxEntries bounds the entries in memory`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users =
                caches.cache<Long, UserDto>("users", source = source::invoke) {
                    ttl = 10.minutes
                    maxEntries = 3
                }

            for (id in 1L..10L) users.get(id)

            assertEquals(10, source.calls)
            assertEquals(3, caches.localEntryCount("users"))
            caches.close()
        }

    @Test
    fun `the value of a hit is the same object that was stored`() =
        runTest {
            val caches = localCaches()
            val value = UserDto("1", "shared")
            val users = caches.cache<Long, UserDto>("users", source = { null }) { ttl = 1.minutes }

            users.put(1, value)

            assertSame(value, users.get(1))
            assertFalse(caches.localEntryCount("users") == 0L)
            caches.close()
        }

    private companion object {
        /** Only so that a broken test fails instead of hanging; never what the test waits for. */
        const val SAFETY_SECONDS = 30L

        /** The fixed message of the wrapper, written out so that a change to it is deliberate. */
        const val SOURCE_CANCELLED_MESSAGE = "The source of truth threw a CancellationException while the load was active"
    }
}
