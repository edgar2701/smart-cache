// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCoroutinesApi::class)

package io.github.edgar2701.smartcache.comparison

import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCaches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val MILLI = 1_000_000L

/** The source of truth of the fakes, so that these tests do not depend on `VersionedSource`. One thread only. */
private class Versions {
    private val versions = HashMap<Long, Long>()

    fun of(key: Long): Long = versions[key] ?: 0

    fun change(key: Long): Long = (of(key) + 1).also { versions[key] = it }
}

private fun item(version: Long) = Item(version, "")

/** Always goes to the source. Counts what it is asked to do. */
private open class Direct(
    protected val versions: Versions,
) : Subject {
    var gets = 0L
    var changes = 0L
    val keys = HashSet<Long>()

    override suspend fun get(key: Long): Item? {
        gets++
        keys += key
        return item(versions.of(key))
    }

    override suspend fun change(key: Long): Long {
        changes++
        keys += key
        return versions.change(key)
    }

    override fun close() {}
}

/** The positive control: caches for ever and a change does not touch the cache. */
private class NeverInvalidates(
    versions: Versions,
) : Direct(versions) {
    private val cache = HashMap<Long, Item>()

    override suspend fun get(key: Long): Item = cache.getOrPut(key) { item(versions.of(key)) }
}

class ReadAndChangeTest {
    private fun TestScope.clock(): () -> Long = { testScheduler.currentTime * MILLI }

    private fun workload(
        keys: Int = 1,
        readers: Int = 2,
        readPause: Duration = 10.milliseconds,
        changePause: Duration? = 50.milliseconds,
        duration: Duration = 1.seconds,
    ) = Workload(
        keys = keys,
        readersPerInstance = readers,
        readPause = readPause,
        changePause = changePause,
        duration = duration,
    )

    @Test
    fun `without changes the local cache of the library gives no old reads`() =
        runTest {
            val source = VersionedSource(Duration.ZERO, admitted = 8, payloadBytes = 16)
            val caches = SmartCaches.local()
            val cache: SmartCache<Long, Item> = caches.cache("items", source = source::load) { ttl = 10.minutes }
            val subject =
                object : Subject {
                    override suspend fun get(key: Long): Item? = cache.get(key)

                    override suspend fun change(key: Long): Long = cache.write(key) { source.change(key) }

                    override fun close() = caches.close()
                }

            val observed =
                subject.use { readAndChange(listOf(it), workload(keys = 4, changePause = null), clock()) }

            assertTrue(observed.reads > 0, "reads")
            assertEquals(0L, observed.changes)
            assertEquals(0L, observed.errors)
            assertEquals(0L, observed.oldReads)
            assertEquals(0L, observed.oldestAge)
        }

    @Test
    fun `an instance that never invalidates gives old reads and their age`() =
        runTest {
            val subject = NeverInvalidates(Versions())

            val observed = readAndChange(listOf(subject), workload(), clock())

            assertTrue(observed.changes > 0, "changes")
            assertTrue(observed.oldReads > 0, "old reads")
            assertTrue(observed.oldReads <= observed.reads, "old reads are reads")
            // Old since the first changes, near the start, until the last reads, near the end.
            assertTrue(observed.oldestAge in 800 * MILLI..1_000 * MILLI, "oldest age ${observed.oldestAge}")
        }

    @Test
    fun `a change made by one instance makes the reads of another one old`() =
        runTest {
            val versions = Versions()
            val writer = Direct(versions)
            val stale = NeverInvalidates(versions)

            val observed = readAndChange(listOf(writer, stale), workload(), clock())

            assertTrue(observed.oldReads > 0, "old reads")
            assertTrue(observed.oldestAge > 0, "age")
        }

    @Test
    fun `an instance that always goes to the source gives no old reads although there are changes`() =
        runTest {
            val versions = Versions()

            val observed = readAndChange(listOf(Direct(versions), Direct(versions)), workload(), clock())

            assertTrue(observed.changes > 0, "changes")
            assertTrue(observed.reads > 0, "reads")
            assertEquals(0L, observed.oldReads)
            assertEquals(0L, observed.oldestAge)
            assertEquals(0L, observed.errors)
        }

    @Test
    fun `a read that started before a change returned is not old although it ends after`() =
        runTest {
            val subject =
                object : Direct(Versions()) {
                    override suspend fun get(key: Long): Item {
                        val atStart = versions.of(key)
                        delay(120)
                        return item(atStart)
                    }
                }

            val observed = readAndChange(listOf(subject), workload(), clock())

            assertTrue(observed.changes > 0, "changes")
            assertTrue(observed.reads > 0, "reads")
            assertEquals(0L, observed.oldReads)
        }

    @Test
    fun `a value read while its change has not returned yet is not old`() =
        runTest {
            val versions = Versions()
            val subject =
                object : Direct(versions) {
                    private val cache = HashMap<Long, Item>()

                    override suspend fun get(key: Long): Item = cache.getOrPut(key) { item(versions.of(key)) }

                    override suspend fun change(key: Long): Long {
                        val version = versions.change(key)
                        delay(30)
                        cache.remove(key)
                        return version
                    }
                }

            val observed = readAndChange(listOf(subject), workload(), clock())

            assertTrue(observed.reads > 0, "reads")
            assertEquals(0L, observed.oldReads)
        }

    @Test
    fun `every instance has its readers and one writer, on no more keys than asked`() =
        runTest {
            val versions = Versions()
            var inFlight = 0
            var mostInFlight = 0
            val instances =
                List(2) {
                    object : Direct(versions) {
                        override suspend fun get(key: Long): Item? {
                            mostInFlight = maxOf(mostInFlight, ++inFlight)
                            delay(5)
                            inFlight--
                            return super.get(key)
                        }
                    }
                }

            val observed = readAndChange(instances, workload(keys = 4, readers = 3), clock())

            assertEquals(6, mostInFlight)
            assertEquals(instances.sumOf { it.gets }, observed.reads)
            assertEquals(instances.sumOf { it.changes }, observed.changes)
            for (instance in instances) {
                // One operation each 50 ms for one second, so one writer.
                assertTrue(instance.changes in 19L..21L, "changes of an instance: ${instance.changes}")
                assertTrue(instance.keys.size in 2..4, "keys used: ${instance.keys}")
            }
        }

    @Test
    fun `operations stop once the duration has passed`() =
        runTest {
            val subject = Direct(Versions())

            readAndChange(listOf(subject), workload(readers = 1), clock())

            assertTrue(testScheduler.currentTime in 1_000L..1_050L, "ended at ${testScheduler.currentTime}")
            // One read each 10 ms.
            assertTrue(subject.gets in 99L..101L, "reads: ${subject.gets}")
        }

    @Test
    fun `an operation that outlasts the duration is not cancelled`() =
        runTest {
            var completed = 0
            val subject =
                object : Direct(Versions()) {
                    override suspend fun get(key: Long): Item? {
                        delay(500)
                        completed++
                        return super.get(key)
                    }
                }

            val observed =
                readAndChange(
                    listOf(subject),
                    workload(readers = 1, changePause = null, duration = 100.milliseconds),
                    clock(),
                )

            assertEquals(1, completed)
            assertEquals(1L, observed.reads)
            assertEquals(500 * MILLI, observed.slowest)
        }

    @Test
    fun `the slowest operation is that of one slow read`() =
        runTest {
            val subject =
                object : Direct(Versions()) {
                    override suspend fun get(key: Long): Item? {
                        delay(if (gets == 5L) 300 else 2)
                        return super.get(key)
                    }
                }

            val observed = readAndChange(listOf(subject), workload(readers = 1), clock())

            assertEquals(300 * MILLI, observed.slowest)
        }

    @Test
    fun `the slowest operation can be a change`() =
        runTest {
            val subject =
                object : Direct(Versions()) {
                    override suspend fun change(key: Long): Long {
                        delay(200)
                        return super.change(key)
                    }
                }

            val observed = readAndChange(listOf(subject), workload(), clock())

            assertEquals(200 * MILLI, observed.slowest)
        }

    @Test
    fun `failed operations are counted and do not end the run`() =
        runTest {
            var failures = 0L
            val subject =
                object : Direct(Versions()) {
                    var attempts = 0L

                    private fun failEveryThird() {
                        if (++attempts % 3 == 0L) {
                            failures++
                            throw IllegalStateException("down")
                        }
                    }

                    override suspend fun get(key: Long): Item? {
                        failEveryThird()
                        return super.get(key)
                    }

                    override suspend fun change(key: Long): Long {
                        failEveryThird()
                        return super.change(key)
                    }
                }

            val observed = readAndChange(listOf(subject), workload(), clock())

            assertTrue(failures > 10, "failures: $failures")
            assertEquals(failures, observed.errors)
            assertTrue(observed.reads + observed.changes >= subject.gets + subject.changes, "successful ones counted")
            assertTrue(testScheduler.currentTime >= 1_000, "ran until the end")
        }

    @Test
    fun `an operation that fails slowly is the slowest one`() =
        runTest {
            val subject =
                object : Direct(Versions()) {
                    override suspend fun get(key: Long): Item? {
                        delay(250)
                        throw IllegalStateException("timed out")
                    }
                }

            val observed = readAndChange(listOf(subject), workload(changePause = null), clock())

            assertTrue(observed.errors > 0, "errors")
            assertEquals(250 * MILLI, observed.slowest)
            assertEquals(0L, observed.oldReads)
        }

    @Test
    fun `a timeout inside an operation is a failed operation, not a cancellation of the run`() =
        runTest {
            val subject =
                object : Direct(Versions()) {
                    override suspend fun get(key: Long): Item? =
                        withTimeout(1.milliseconds) {
                            delay(50)
                            null
                        }
                }

            val observed = readAndChange(listOf(subject), workload(), clock())

            // Both readers go on until the end: one failure each 11 ms each.
            assertTrue(observed.errors in 170L..190L, "errors: ${observed.errors}")
            assertTrue(observed.changes > 0, "changes")
            assertTrue(testScheduler.currentTime >= 1_000, "ran until the end")
        }

    @Test
    fun `cancelling the caller stops the run and is not counted as a failure`() =
        runTest {
            val subject = Direct(Versions())
            var returned = false
            val run =
                async {
                    readAndChange(listOf(subject), workload(duration = 1.minutes), clock())
                    returned = true
                }
            advanceTimeBy(100)

            run.cancel(CancellationException("stop"))
            run.join()
            val operations = subject.gets + subject.changes
            advanceTimeBy(1_000)

            assertTrue(run.isCancelled, "cancelled")
            assertTrue(!returned, "no result")
            assertEquals(operations, subject.gets + subject.changes)
        }

    @Test
    fun `a change that fails after the source is an error and makes later reads of the former version old`() =
        runTest {
            val versions = Versions()
            var failed = 0L
            val subject =
                object : Direct(versions) {
                    private val cache = HashMap<Long, Item>()

                    override suspend fun get(key: Long): Item = cache.getOrPut(key) { item(versions.of(key)) }

                    override suspend fun change(key: Long): Long {
                        failed++
                        throw ChangeFailedAfterSource(versions.change(key), IllegalStateException("DEL failed"))
                    }
                }

            val observed = readAndChange(listOf(subject), workload(), clock())

            assertTrue(failed > 0, "changes tried")
            assertEquals(failed, observed.errors)
            assertEquals(0L, observed.changes)
            assertTrue(observed.oldReads > 0, "old reads")
            assertTrue(observed.oldestAge in 800 * MILLI..1_000 * MILLI, "oldest age ${observed.oldestAge}")
        }
}
