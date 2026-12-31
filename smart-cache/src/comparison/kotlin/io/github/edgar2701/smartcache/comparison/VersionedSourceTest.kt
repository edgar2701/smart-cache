// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.edgar2701.smartcache.comparison

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class VersionedSourceTest {
    private fun source(
        delay: Duration = 100.milliseconds,
        admitted: Int = 64,
        payloadBytes: Int = 16,
    ) = VersionedSource(delay, admitted, payloadBytes)

    @Test
    fun `a key never changed is at version zero`() =
        runTest {
            assertEquals(0L, source().load(1).version)
        }

    @Test
    fun `each change gives the next version of its key only`() =
        runTest {
            val source = source()

            assertEquals(1L, source.change(1))
            assertEquals(2L, source.change(1))
            assertEquals(1L, source.change(2))

            assertEquals(2L, source.load(1).version)
            assertEquals(1L, source.load(2).version)
            assertEquals(0L, source.load(3).version)
        }

    @Test
    fun `a change takes no time`() =
        runTest {
            source().change(1)

            assertEquals(0L, testScheduler.currentTime)
        }

    @Test
    fun `a load takes the delay`() =
        runTest {
            source().load(1)

            assertEquals(100L, testScheduler.currentTime)
        }

    @Test
    fun `a load with an odd delay takes exactly the delay and reads the version part way through`() =
        runTest {
            val source = source(delay = 5.milliseconds)
            val changedBeforeTheRead = async { source.load(1) }
            val changedAfterTheRead = async { source.load(2) }
            advanceTimeBy(1)
            runCurrent()
            source.change(1)
            advanceTimeBy(2)
            runCurrent()
            source.change(2)

            assertEquals(1L, changedBeforeTheRead.await().version)
            assertEquals(0L, changedAfterTheRead.await().version)
            assertEquals(5L, testScheduler.currentTime)
        }

    @Test
    fun `a change in the first half of a load is seen`() =
        runTest {
            val source = source()
            val load = async { source.load(1) }
            advanceTimeBy(49)
            runCurrent()

            source.change(1)

            assertEquals(1L, load.await().version)
        }

    @Test
    fun `a change in the second half of a load is not seen by it`() =
        runTest {
            val source = source()
            val load = async { source.load(1) }
            advanceTimeBy(51)
            runCurrent()

            source.change(1)

            assertEquals(0L, load.await().version)
        }

    @Test
    fun `the payload has the size asked for, in ASCII`() =
        runTest {
            for (size in listOf(0, 1, 1_000)) {
                val payload = source(payloadBytes = size).load(1).payload

                assertEquals(size, payload.length, "size $size")
                assertTrue(payload.all { it.code < 128 }, "payload of $size is ASCII")
            }
        }

    @Test
    fun `no more loads than admitted are inside at once`() =
        runTest {
            val source = source(admitted = 2)
            val finished = mutableListOf<Long>()

            List(5) { launch { source.load(it.toLong()).also { finished += testScheduler.currentTime } } }
                .forEach { it.join() }

            assertEquals(listOf(100L, 100L, 200L, 200L, 300L), finished)
        }

    @Test
    fun `a load that waited for its place reads the version once it has it`() =
        runTest {
            val source = source(admitted = 1)
            val first = async { source.load(1) }
            val second = async { source.load(1) }
            advanceTimeBy(60)
            runCurrent()

            source.change(1)

            assertEquals(0L, first.await().version)
            assertEquals(1L, second.await().version)
        }

    @Test
    fun `a cancelled load gives its place back`() =
        runTest {
            val source = source(admitted = 1)
            val cancelled = launch { source.load(1) }
            advanceTimeBy(10)
            cancelled.cancelAndJoin()

            source.load(2)

            assertEquals(110L, testScheduler.currentTime)
        }

    @Test
    fun `calls counts every load that began, the ones waiting for a place included`() =
        runTest {
            val source = source(admitted = 2)
            assertEquals(0L, source.calls)

            val loads = List(10) { async { source.load(1) } }
            runCurrent()

            assertEquals(10L, source.calls)
            loads.awaitAll()
            assertEquals(10L, source.calls)
        }

    @Test
    fun `resetCalls starts the count again and keeps the versions`() =
        runTest {
            val source = source()
            source.change(1)
            source.load(1)

            source.resetCalls()

            assertEquals(0L, source.calls)
            assertEquals(1L, source.load(1).version)
            assertEquals(1L, source.calls)
        }

    @Test
    fun `calls and versions are exact with many callers on several threads`() =
        runTest {
            val source = source(delay = Duration.ZERO, admitted = 8)

            val versions =
                withContext(Dispatchers.Default) {
                    List(1_000) { async { source.load(1) } }.awaitAll()
                    List(1_000) { async { source.change(1) } }.awaitAll()
                }

            assertEquals(1_000L, source.calls)
            assertEquals((1L..1_000L).toList(), versions.sorted())
        }
}
