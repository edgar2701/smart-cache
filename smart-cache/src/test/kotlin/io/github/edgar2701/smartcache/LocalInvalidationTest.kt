// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/** Brief, "Pruebas": `invalidate` and `put` during a load, and `write`. */
class LocalInvalidationTest {
    /** The four steps of §3's `get` after the mark, where a test can pause a load. */
    private enum class Step { AFTER_MARK, AFTER_SOURCE, BEFORE_STORE, AFTER_STORE }

    private fun checkpointsAt(
        step: Step,
        gate: Gate,
    ): Checkpoints =
        when (step) {
            Step.AFTER_MARK -> Checkpoints(afterMark = { gate.pass() })
            Step.AFTER_SOURCE -> Checkpoints(afterSource = { gate.pass() })
            Step.BEFORE_STORE -> Checkpoints(beforeStore = { gate.pass() })
            Step.AFTER_STORE -> Checkpoints(afterStore = { gate.pass() })
        }

    @Test
    fun `an invalidate during the load stops it from storing, at every step`() {
        for (step in Step.values()) {
            runTest {
                val gate = Gate()
                val caches = localCaches(checkpointsAt(step, gate))
                val source = CountingSource()
                val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

                val loading = async { users.get(1) }
                gate.reached.await()
                users.invalidate(1)
                gate.release.complete(Unit)
                loading.await()

                assertEquals(1, source.calls, "$step")
                users.get(1)
                assertEquals(2, source.calls, "$step: the invalidated load left nothing in memory")
                caches.close()
            }
        }
    }

    @Test
    fun `a read after the invalidate does not join the earlier load, and the earlier load leaves the later one alone`() =
        runTest {
            val caches = localCaches()
            val firstGate = CompletableDeferred<Unit>()
            val secondGate = CompletableDeferred<Unit>()
            // Call 1 is the load F1 and call 2 the load F2; both wait for their gate.
            var call = 0
            val source =
                CountingSource {
                    when (++call) {
                        1 -> firstGate.await().let { UserDto("1", "old") }
                        2 -> secondGate.await().let { UserDto("1", "new") }
                        else -> UserDto("1", "third")
                    }
                }
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            val readerOne = async { users.get(1) }
            runCurrent()
            users.invalidate(1)
            val readerTwo = async { users.get(1) }
            runCurrent()
            assertEquals(2, source.calls, "the read after the invalidate started its own load")

            // F1 finishes while F2 is still running: it must not take F2's place in the map.
            firstGate.complete(Unit)
            runCurrent()
            assertEquals(UserDto("1", "old"), readerOne.await())
            val readerThree = async { users.get(1) }
            runCurrent()
            assertEquals(2, source.calls, "the third read joined F2: one load per key at a time")

            secondGate.complete(Unit)
            assertEquals(UserDto("1", "new"), readerTwo.await())
            assertEquals(UserDto("1", "new"), readerThree.await())
            assertEquals(UserDto("1", "new"), users.get(1), "the earlier load did not overwrite the newer value")
            assertEquals(2, source.calls)
            caches.close()
        }

    @Test
    fun `invalidate removes a cached entry`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            users.get(1)
            users.invalidate(1)
            users.get(1)

            assertEquals(2, source.calls)
            caches.close()
        }

    @Test
    fun `a put during the load wins over the load`() {
        for (step in Step.values()) {
            runTest {
                val gate = Gate()
                val caches = localCaches(checkpointsAt(step, gate))
                val source = CountingSource()
                val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
                val put = UserDto("1", "put")

                val loading = async { users.get(1) }
                gate.reached.await()
                users.put(1, put)
                gate.release.complete(Unit)
                loading.await()

                assertSame(put, users.get(1), "$step")
                assertEquals(1, source.calls, "$step")
                caches.close()
            }
        }
    }

    @Test
    fun `put replaces a cached value`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }

            users.get(1)
            users.put(1, UserDto("1", "put"))

            assertEquals(UserDto("1", "put"), users.get(1))
            assertEquals(1, source.calls)
            caches.close()
        }

    @Test
    fun `write runs the block once, returns its result and invalidates all its keys`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            for (id in 1L..3L) users.get(id)
            var runs = 0

            val result =
                users.write(1, 2) {
                    runs++
                    "saved"
                }

            assertEquals("saved", result)
            assertEquals(1, runs)
            users.get(3)
            assertEquals(3, source.calls, "key 3 was not part of the write")
            users.get(1)
            users.get(2)
            assertEquals(5, source.calls, "keys 1 and 2 were invalidated")
            caches.close()
        }

    @Test
    fun `write does not cache its result`() =
        runTest {
            val caches = localCaches()
            val users = caches.cache<Long, UserDto>("users", source = { null }) { ttl = 10.minutes }

            users.write(1) { UserDto("1", "written") }

            assertEquals(0, caches.localEntryCount("users"))
            caches.close()
        }

    @Test
    fun `write invalidates and keeps the original error when the block fails`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            users.get(1)
            users.get(2)
            val failure = IllegalStateException("POST failed")

            val thrown =
                assertThrowsSuspend<IllegalStateException> {
                    users.write(1, 2) { throw failure }
                }

            assertSame(failure, thrown)
            assertEquals(0, failure.suppressed.size)
            users.get(1)
            users.get(2)
            assertEquals(4, source.calls)
            caches.close()
        }

    @Test
    fun `write invalidates when the block is cancelled`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            users.get(1)
            users.get(2)

            val writing = launch { users.write(1, 2) { awaitCancellation() } }
            runCurrent()
            writing.cancel()
            advanceUntilIdle()

            assertTrue(writing.isCancelled)
            users.get(1)
            users.get(2)
            assertEquals(4, source.calls)
            caches.close()
        }

    @Test
    fun `write finishes a suspended invalidation even when the caller is cancelled during the block`() =
        runTest {
            val gate = Gate()
            val caches = localCaches(Checkpoints(beforeInvalidate = { gate.pass() }))
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            users.get(1)
            users.get(2)
            var thrown: Throwable? = null

            val writing =
                launch {
                    try {
                        users.write(1, 2) { awaitCancellation() }
                    } catch (failure: Throwable) {
                        thrown = failure
                        throw failure
                    }
                }
            runCurrent()
            writing.cancel()
            gate.reached.await()
            // The caller is cancelled and the invalidation is suspended: only NonCancellable lets it go on.
            gate.release.complete(Unit)
            advanceUntilIdle()

            assertTrue(writing.isCancelled)
            assertTrue(thrown is CancellationException, "the caller gets its cancellation, got $thrown")
            users.get(1)
            users.get(2)
            assertEquals(4, source.calls, "both keys were dropped")
            caches.close()
        }

    @Test
    fun `write finishes a suspended invalidation when the caller is cancelled during it`() =
        runTest {
            val gate = Gate()
            val caches = localCaches(Checkpoints(beforeInvalidate = { gate.pass() }))
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            users.get(1)
            users.get(2)
            var result: String? = null
            val writing = launch { result = users.write(1, 2) { "written" } }
            gate.reached.await()
            writing.cancel()
            runCurrent()
            gate.release.complete(Unit)
            advanceUntilIdle()

            // The block and the invalidation have both run, so write returns the block's result; the caller's coroutine
            // still ends cancelled, at its next suspension point.
            assertEquals("written", result, "write returned the result of the block")
            assertTrue(writing.isCancelled, "the caller keeps its cancellation")
            users.get(1)
            users.get(2)
            assertEquals(4, source.calls, "both keys were dropped")
            caches.close()
        }

    @Test
    fun `write passes on unwrapped a CancellationException of the block when the caller was not cancelled, and invalidates`() =
        runTest {
            val caches = localCaches()
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            users.get(1)
            users.get(2)
            val failure = CancellationException("x")

            val thrown = assertThrowsSuspend<CancellationException> { users.write(1, 2) { throw failure } }

            // §2: the block runs in the caller's coroutine, so its errors arrive as they are, cancellations included.
            assertSame(failure, thrown)
            users.get(1)
            users.get(2)
            assertEquals(4, source.calls)
            caches.close()
        }

    @Test
    fun `an invalidation error is added as suppressed to the error of the block`() =
        runTest {
            val broken = IllegalArgumentException("invalidation failed")
            val caches = localCaches(Checkpoints(beforeInvalidate = { throw broken }))
            val users = caches.cache<Long, UserDto>("users", source = { null }) { ttl = 10.minutes }
            val failure = IllegalStateException("POST failed")

            val thrown = assertThrowsSuspend<IllegalStateException> { users.write(1) { throw failure } }

            assertSame(failure, thrown)
            assertEquals(listOf<Throwable>(broken), failure.suppressed.toList())
            caches.close()
        }

    @Test
    fun `an invalidation error surfaces when the block succeeded and the other keys are still invalidated`() =
        runTest {
            val broken = IllegalArgumentException("invalidation failed")
            val caches =
                localCaches(
                    Checkpoints(beforeInvalidate = { key -> if (key == "1") throw broken }),
                )
            val source = CountingSource()
            val users = caches.cache<Long, UserDto>("users", source = source::invoke) { ttl = 10.minutes }
            users.get(2)

            val thrown = assertThrowsSuspend<IllegalArgumentException> { users.write(1, 2) { "ok" } }

            assertSame(broken, thrown)
            users.get(2)
            assertEquals(2, source.calls, "key 2 was invalidated although key 1 failed")
            caches.close()
        }

    @Test
    fun `write with an empty key does not run the block`() =
        runTest {
            val caches = localCaches()
            val users = caches.cache<String, UserDto>("users", source = { null }) { ttl = 10.minutes }
            var runs = 0

            assertThrowsSuspend<IllegalArgumentException> {
                users.write("a", "") {
                    runs++
                }
            }

            assertEquals(0, runs)
            caches.close()
        }
}
