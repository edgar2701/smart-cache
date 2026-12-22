// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.internal.CacheRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * `loadTimeout` measures only the query to the source of truth, not the reads and writes in Valkey (those are bounded by
 * GLIDE's `requestTimeout`). It still frees the key when the source blocks its thread.
 */
class LoadTimeoutScopeTest {
    @Test
    fun `a GET in Valkey slower than loadTimeout does not time the load out`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.hook = { op, _ -> if (op == L2Op.GET) delay(10.seconds) }
            val caches = remoteCaches(l2)
            val source = CountingSource()
            val users =
                caches.cache<Long, UserDto>("users", source = source::invoke) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }

            val reader = async { runCatching { users.get(1) } }
            advanceTimeBy(10.seconds)
            runCurrent()

            val outcome = reader.await()
            assertEquals(UserDto("1", "name-1"), outcome.getOrNull(), "got ${outcome.exceptionOrNull()}")
            assertEquals(1, source.calls)
            caches.close()
        }

    @Test
    fun `a SET in Valkey slower than loadTimeout does not time the load out and the value is stored`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.hook = { op, _ -> if (op == L2Op.SET) delay(10.seconds) }
            val caches = remoteCaches(l2)
            val users =
                caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }

            val reader = async { runCatching { users.get(1) } }
            advanceTimeBy(10.seconds)
            runCurrent()

            val outcome = reader.await()
            assertEquals(UserDto("1", "name-1"), outcome.getOrNull(), "got ${outcome.exceptionOrNull()}")
            assertNotNull(l2.peek("app:users:1"), "the value was stored")
            caches.close()
        }

    @Test
    fun `a source slower than loadTimeout times out counted from the start of the source and the key is freed`() =
        runTest {
            val l2 = InMemoryL2Store()
            l2.hook = { op, _ -> if (op == L2Op.GET) delay(3.seconds) }
            val caches = remoteCaches(l2)
            var hang = true
            val source = CountingSource { if (hang) awaitCancellation() else UserDto("1", "second") }
            val users =
                caches.cache<Long, UserDto>("users", source = source::invoke) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }

            val waiters = List(3) { async { runCatching { users.get(1) } } }
            advanceTimeBy(3.seconds)
            runCurrent() // the GET is over: the source starts now, at t = 3 s
            advanceTimeBy(4.seconds) // t = 7 s: more than loadTimeout since the load began, less since the source began
            runCurrent()
            assertTrue(waiters.none { it.isCompleted }, "the deadline counts from the source, not from the GET")
            advanceTimeBy(1.seconds)
            runCurrent() // t = 8 s

            val errors = waiters.map { it.await().exceptionOrNull() }
            assertTrue(errors.all { it is LoadTimeoutException }, "got $errors")
            assertEquals(0, caches.loadsInFlight("users"), "the key is free")
            assertTrue(l2.setCalls.isEmpty())
            hang = false
            val again = async { users.get(1) }
            advanceTimeBy(4.seconds)
            runCurrent()
            assertEquals(UserDto("1", "second"), again.await())
            caches.close()
        }

    @Test
    fun `in remote a source that blocks its thread is still timed out by the timer alone`() =
        runTest {
            val loadThread = Executors.newSingleThreadExecutor { Thread(it, "blocked-load").apply { isDaemon = true } }
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val calls = AtomicInteger()
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val l2 = InMemoryL2Store()
            val caches =
                SmartCaches(
                    CacheRuntime(
                        ticker = Ticker { testScheduler.currentTime * 1_000_000L },
                        dispatcher = loadThread.asCoroutineDispatcher(),
                        executor = Executor { it.run() },
                        timerDispatcher = testDispatcher,
                    ),
                    l2,
                    "app",
                )
            val users =
                caches.cache<Long, UserDto>(
                    "users",
                    source = {
                        calls.incrementAndGet()
                        started.countDown()
                        release.await(SAFETY_SECONDS, TimeUnit.SECONDS) // blocks the only load thread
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
                assertEquals(0, caches.loadsInFlight("users"), "the key is free")
                assertEquals(1, calls.get())
            } finally {
                release.countDown()
                caches.close()
                loadThread.shutdownNow()
            }
        }

    @Test
    fun `local mode keeps its timeout behavior when the source is slow`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource { awaitCancellation() }
            val users =
                caches.cache<Long, UserDto>("users", source = source::invoke) {
                    ttl = 10.minutes
                    loadTimeout = 5.seconds
                }
            val waiter = async { runCatching { users.get(1) } }
            runCurrent()
            advanceTimeBy(5.seconds)
            runCurrent()
            val error = waiter.await().exceptionOrNull()
            assertTrue(error is LoadTimeoutException && error !is CancellationException, "got $error")
            caches.close()
        }

    private companion object {
        const val SAFETY_SECONDS = 30L
    }
}
