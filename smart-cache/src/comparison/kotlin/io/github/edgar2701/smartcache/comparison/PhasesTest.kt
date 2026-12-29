// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.edgar2701.smartcache.comparison

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

private const val MS = 1_000_000L

/**
 * A fake whose reads and changes take what [readTime] and [changeTime] say for the virtual millisecond at which they
 * start, and fail at their end if [readFails] says so. Records when each operation started. One thread only.
 */
private class Timed(
    private val now: () -> Long,
    private val readTime: (startedAt: Long) -> Long = { 0 },
    private val changeTime: (startedAt: Long) -> Long = { 0 },
    private val readFails: (startedAt: Long) -> Boolean = { false },
) : Subject {
    val readStarts = ArrayList<Long>()
    val changeStarts = ArrayList<Long>()
    var reading = 0
    var completedReads = 0
    private var version = 0L

    override suspend fun get(key: Long): Item {
        val startedAt = now()
        readStarts += startedAt
        val atStart = version
        reading++
        delay(readTime(startedAt))
        reading--
        completedReads++
        check(!readFails(startedAt)) { "read failed" }
        return Item(atStart, "")
    }

    override suspend fun change(key: Long): Long {
        val startedAt = now()
        changeStarts += startedAt
        delay(changeTime(startedAt))
        return ++version
    }

    override fun close() {}
}

class PhasesTest {
    private fun TestScope.clock(): () -> Long = { testScheduler.currentTime * MS }

    private fun TestScope.timed(
        readTime: (Long) -> Long = { 0 },
        changeTime: (Long) -> Long = { 0 },
        readFails: (Long) -> Boolean = { false },
    ) = Timed({ testScheduler.currentTime }, readTime, changeTime, readFails)

    // Not used by the phases: zero, so that a run that obeys it does nothing.
    private fun load(
        readers: Int = 1,
        changePause: Duration? = null,
        duration: Duration = Duration.ZERO,
    ) = Workload(
        keys = 1,
        readersPerInstance = readers,
        readPause = 10.milliseconds,
        changePause = changePause,
        duration = duration,
    )

    @Test
    fun `one result per phase, the phases one after another, whatever the duration of the workload`() =
        runTest {
            val subject = timed()
            val begun = ArrayList<Long>()

            fun phase(millis: Long): suspend () -> Unit =
                {
                    begun += testScheduler.currentTime
                    delay(millis)
                }

            val observed =
                readAndChangeInPhases(listOf(subject), load(), clock(), listOf(phase(1_005), phase(505), phase(1_005)))

            assertEquals(listOf(0L, 1_005L, 1_510L), begun)
            // One read each 10 ms: 0..1000, 1010..1500 and 1510..2510.
            assertEquals(listOf(101L, 50L, 101L), observed.map { it.reads })
            assertEquals(listOf(0L, 0L, 0L), observed.map { it.errors })
        }

    @Test
    fun `a longer duration in the workload does not keep the load going`() =
        runTest {
            val subject = timed()

            val observed =
                readAndChangeInPhases(
                    listOf(subject),
                    load(changePause = 50.milliseconds, duration = 1.minutes),
                    clock(),
                    listOf({ delay(105) }),
                )

            assertEquals(1, observed.size)
            assertTrue(testScheduler.currentTime in 105L..155L, "ended at ${testScheduler.currentTime}")
        }

    @Test
    fun `no operation starts after the last phase ends`() =
        runTest {
            val subject = timed()

            readAndChangeInPhases(
                listOf(subject),
                load(readers = 3, changePause = 7.milliseconds),
                clock(),
                listOf({ delay(105) }, { delay(100) }),
            )
            val operations = subject.readStarts.size + subject.changeStarts.size
            advanceTimeBy(1_000)

            assertTrue(subject.readStarts.all { it <= 205 }, "reads: ${subject.readStarts.max()}")
            assertTrue(subject.changeStarts.all { it <= 205 }, "changes: ${subject.changeStarts.max()}")
            assertEquals(operations, subject.readStarts.size + subject.changeStarts.size)
        }

    @Test
    fun `the load does not stop at the border between two phases`() =
        runTest {
            val subject = timed(readTime = { 40 })
            var underWayAtTheBorder = 0

            readAndChangeInPhases(
                listOf(subject),
                load(),
                clock(),
                listOf(
                    { delay(1_020) },
                    {
                        underWayAtTheBorder = subject.reading
                        delay(200)
                    },
                ),
            )

            // The read that started at 1000 is in flight at 1020, and the next one starts 50 ms after it.
            assertEquals(1, underWayAtTheBorder)
            assertTrue(1_050L in subject.readStarts, "starts: ${subject.readStarts.takeLast(6)}")
            assertEquals(subject.readStarts.size, subject.completedReads)
        }

    @Test
    fun `an operation that ends in the next phase counts, with its slowness, in the one where it started`() =
        runTest {
            val subject =
                timed(
                    readTime = { if (it in 990..1_002) 300 else 2 },
                    changeTime = { if (it in 980..1_002) 400 else 2 },
                )

            val (first, second) =
                readAndChangeInPhases(
                    listOf(subject),
                    load(changePause = 50.milliseconds),
                    clock(),
                    listOf({ delay(1_002) }, { delay(1_003) }),
                )

            assertEquals(subject.readStarts.count { it < 1_002 }.toLong(), first.reads)
            assertEquals(subject.readStarts.count { it > 1_002 }.toLong(), second.reads)
            assertEquals(subject.changeStarts.count { it < 1_002 }.toLong(), first.changes)
            assertEquals(subject.changeStarts.count { it > 1_002 }.toLong(), second.changes)
            assertEquals(400 * MS, first.slowest)
            assertEquals(2 * MS, second.slowest)
        }

    @Test
    fun `what is under way when the last phase returns is finished and counted in it`() =
        runTest {
            val subject = timed(readTime = { 500 })

            val (first, last) =
                readAndChangeInPhases(listOf(subject), load(), clock(), listOf({ delay(50) }, { delay(50) }))

            assertEquals(1L, first.reads)
            assertEquals(500 * MS, first.slowest)
            assertEquals(0L, last.reads)
            assertEquals(1, subject.completedReads)
        }

    @Test
    fun `a change of one phase makes the reads of the next one old, with the age counted from the change`() =
        runTest {
            var version = 0L
            var cached: Item? = null
            // One change, at about 500 ms, that leaves the cached value in place.
            val subject =
                object : Subject {
                    override suspend fun get(key: Long): Item = cached ?: Item(version, "").also { cached = it }

                    override suspend fun change(key: Long): Long {
                        if (testScheduler.currentTime in 500L..549L) version++
                        return version
                    }

                    override fun close() {}
                }

            val (first, second) =
                readAndChangeInPhases(
                    listOf(subject),
                    load(changePause = 50.milliseconds),
                    clock(),
                    listOf({ delay(1_005) }, { delay(1_000) }),
                )

            assertTrue(first.oldReads in 1 until first.reads, "first: $first")
            assertTrue(second.reads > 0, "reads")
            assertEquals(second.reads, second.oldReads)
            assertTrue(first.oldestAge in 400 * MS..505 * MS, "first: $first")
            assertTrue(second.oldestAge in 1_400 * MS..1_505 * MS, "second: $second")
            assertTrue(checkNotNull(first.lastOldReadAt) < 1_005 * MS, "first: $first")
            assertTrue(checkNotNull(second.lastOldReadAt) > 1_005 * MS, "second: $second")
        }

    @Test
    fun `an error goes to the phase in which its operation started`() =
        runTest {
            val subject =
                timed(
                    readTime = { if (it in 990..1_002) 300 else 2 },
                    readFails = { it in 990..1_002 || it in 1_500..1_511 || it in 1_800..1_811 },
                )

            val (first, second) =
                readAndChangeInPhases(listOf(subject), load(), clock(), listOf({ delay(1_002) }, { delay(1_003) }))

            assertEquals(1L, first.errors)
            assertEquals(2L, second.errors)
            assertEquals(300 * MS, first.slowest)
        }

    @Test
    fun `a phase that throws stops the load, no later phase runs and its exception goes out`() =
        runTest {
            val subject = timed()
            var thirdRan = false

            val outcome =
                runCatching {
                    readAndChangeInPhases(
                        listOf(subject),
                        load(readers = 2, changePause = 50.milliseconds),
                        clock(),
                        listOf(
                            { delay(100) },
                            {
                                delay(100)
                                throw IllegalStateException("cannot stop Valkey")
                            },
                            { thirdRan = true },
                        ),
                    )
                }
            val operations = subject.readStarts.size + subject.changeStarts.size
            advanceTimeBy(1_000)

            val failure = outcome.exceptionOrNull()
            assertTrue(failure is IllegalStateException, "failure: $failure")
            assertEquals("cannot stop Valkey", failure?.message)
            assertTrue(!thirdRan, "third phase")
            assertEquals(operations, subject.readStarts.size + subject.changeStarts.size)
            assertTrue(subject.readStarts.all { it <= 200 }, "reads: ${subject.readStarts.max()}")
        }

    @Test
    fun `cancelling the caller stops the phases and the load`() =
        runTest {
            val subject = timed()
            var secondRan = false
            val run =
                async {
                    readAndChangeInPhases(
                        listOf(subject),
                        load(),
                        clock(),
                        listOf({ delay(60_000) }, { secondRan = true }),
                    )
                }
            advanceTimeBy(100)

            run.cancel(CancellationException("stop"))
            run.join()
            val operations = subject.readStarts.size
            advanceTimeBy(1_000)

            assertTrue(run.isCancelled, "cancelled")
            assertTrue(!secondRan, "second phase")
            assertEquals(operations, subject.readStarts.size)
        }

    @Test
    fun `the median read is the nearest rank of the latencies of the reads`() =
        runTest {
            // Sorted 1, 2, 3, 4, 5, 100: the median is 3; neither the mean nor the upper middle value.
            val latencies = longArrayOf(5, 1, 3, 100, 4, 2)
            var next = 0
            val subject = timed(readTime = { latencies[next++] })

            // They start at 0, 15, 26, 39, 149 and 163 ms.
            val observed = readAndChange(listOf(subject), load(duration = 170.milliseconds), clock())

            assertEquals(6L, observed.reads)
            assertEquals(3 * MS, observed.medianRead)
        }

    @Test
    fun `failed reads do not count in the median read`() =
        runTest {
            var attempts = 0
            var failing = false
            val subject =
                timed(
                    readTime = {
                        failing = attempts++ % 3 != 0
                        if (failing) 500 else 3
                    },
                    readFails = { failing },
                )

            val observed = readAndChange(listOf(subject), load(duration = 5_000.milliseconds), clock())

            assertTrue(observed.errors > observed.reads, "observed: $observed")
            assertEquals(3 * MS, observed.medianRead)
        }

    @Test
    fun `changes do not count in the median read`() =
        runTest {
            val subject = timed(readTime = { 40 }, changeTime = { 1 })

            val observed =
                readAndChange(
                    listOf(subject),
                    load(changePause = 1.milliseconds, duration = 1_000.milliseconds),
                    clock(),
                )

            assertTrue(observed.changes > observed.reads, "observed: $observed")
            assertEquals(40 * MS, observed.medianRead)
        }

    @Test
    fun `the median read is zero without reads that succeeded`() =
        runTest {
            val noReaders =
                readAndChange(
                    listOf(timed()),
                    load(readers = 0, changePause = 10.milliseconds, duration = 100.milliseconds),
                    clock(),
                )
            val allFail =
                readAndChange(
                    listOf(timed(readTime = { 5 }, readFails = { true })),
                    load(duration = 100.milliseconds),
                    clock(),
                )

            assertEquals(0L, noReaders.medianRead)
            assertTrue(allFail.errors > 0, "errors")
            assertEquals(0L, allFail.medianRead)
        }

    @Test
    fun `each phase has the median of its own reads`() =
        runTest {
            val subject = timed(readTime = { if (it < 1_005) 5 else 20 })

            val observed =
                readAndChangeInPhases(
                    listOf(subject),
                    load(),
                    clock(),
                    listOf({ delay(1_005) }, { delay(1_000) }, {}),
                )

            assertEquals(listOf(5 * MS, 20 * MS, 0L), observed.map { it.medianRead })
        }
}
