// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.InvalidationBus
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * §3.2, with test doubles and virtual time: once Valkey answers again, the instance returns to normal mode while changes
 * of different keys keep arriving at a steady rate, faster or slower than one-by-one deletion can follow.
 *
 * Deleting one pending key costs 10 ms (in `tiered`, 5 ms of `DEL` and 5 ms of notice; in `remote`, 10 ms of `DEL`), so
 * a serial recovery handles 100 keys per second. Each key is changed once: it holds `old` in Valkey (and, in `tiered`,
 * in memory) before the outage, and the source says `new` from the moment it changes.
 */
class OutageSustainedWritesTest {
    @ParameterizedTest(name = "{0}: one change every {1} ms")
    @CsvSource(
        // 200 per second, twice what a serial recovery deletes.
        "tiered, 5",
        "remote, 5",
        // About 91 per second, a little under it.
        "tiered, 11",
        "remote, 11",
        // 50 per second, half of it.
        "tiered, 20",
        "remote, 20",
    )
    fun `the instance returns to normal mode while changes keep arriving`(
        mode: String,
        periodMillis: Long,
    ) = runTest {
        val run = SustainedRun(this, tiered = mode == "tiered", period = periodMillis.milliseconds)
        try {
            run.execute()
        } finally {
            run.stop()
        }
    }

    private class SustainedRun(
        private val test: TestScope,
        private val tiered: Boolean,
        private val period: Duration,
    ) {
        private val outage = 10.seconds
        private val bound = 30.seconds
        private val tick = 100.milliseconds

        private val l2 = InMemoryL2Store()
        private val hub = InMemoryBusHub()
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        private val changed = HashSet<Long>()

        /** Keys whose `invalidate` already returned: from then on no read may give their old value. */
        private val done = ArrayList<Long>()
        private val deletedAfterChange = HashSet<String>()
        private val stale = ArrayList<String>()
        private val started = AtomicInteger()
        private var writing = true
        private var writer: Job? = null
        private var reader: Job? = null

        private val source = CountingSource { id -> UserDto(id.toString(), if (id in changed) "new" else "old") }
        private val caches: SmartCaches
        private val users: SmartCache<Long, UserDto>

        /** Enough keys for the writes to last the outage, the bound and a margin. */
        private val keys = ((outage + bound + 5.seconds) / period).toLong()

        init {
            l2.hook = { op, _ -> if (op == L2Op.DELETE) spend(if (tiered) 5.milliseconds else 10.milliseconds) }
            l2.afterOp = { op, key ->
                if (op == L2Op.DELETE && key.substringAfterLast(':').toLong() in changed) deletedAfterChange += key
            }
            caches =
                if (tiered) {
                    test.tieredCaches(l2, SlowBus(hub.bus()) { spend(5.milliseconds) }, originId = "me")
                } else {
                    test.remoteCaches(l2)
                }
            users =
                caches.cache("users", source = source::invoke) {
                    ttl = 10.minutes
                    if (tiered) localTtl = 1.minutes
                }
        }

        /** Virtual time, also from the unconfined coroutine that runs an order, where a plain `delay` would be real. */
        private suspend fun spend(duration: Duration) = withContext(dispatcher) { delay(duration) }

        private fun advance(duration: Duration) {
            test.advanceTimeBy(duration)
            test.runCurrent()
        }

        private suspend fun read(id: Long) {
            val value = users.get(id)
            if (value?.name != "new") stale += "key $id at ${test.testScheduler.currentTime} ms: ${value?.name}"
        }

        fun execute() {
            val warm = test.launch { for (id in 0 until keys) users.get(id) }
            test.runCurrent()
            assertTrue(warm.isCompleted, "the old values are loaded before the outage")
            assertEquals(keys.toInt(), l2.keys.size)

            l2.goDown()
            writer =
                test.launch {
                    var id = 0L
                    while (writing && id < keys) {
                        val key = id++
                        changed += key
                        started.incrementAndGet()
                        test.launch {
                            users.invalidate(key)
                            done += key
                            read(key)
                        }
                        delay(period)
                    }
                }
            // The latest changed keys and random earlier ones, all along: also those still waiting to be deleted.
            reader =
                test.launch {
                    val random = Random(1)
                    while (writing) {
                        delay(7.milliseconds)
                        if (done.isEmpty()) continue
                        read(done.last())
                        read(done[random.nextInt(done.size)])
                    }
                }

            advance(outage)
            assertTrue(caches.isInOutage(), "the changes without answer entered outage mode")
            val pendingAtReturn = caches.pendingCount()
            l2.recover()

            var elapsed = Duration.ZERO
            while (elapsed < bound && caches.isInOutage()) {
                advance(tick)
                elapsed += tick
            }
            assertFalse(
                caches.isInOutage(),
                "still in outage mode $elapsed after Valkey is back, with a change every $period still arriving: " +
                    "$pendingAtReturn pending keys when it came back, ${caches.pendingCount()} pending now, " +
                    "${started.get()} changes made",
            )

            // The writes go on for a while in normal mode, and the instance stays in it.
            advance(3.seconds)
            assertTrue(writer?.isActive == true, "the writes were still arriving")
            assertFalse(caches.isInOutage(), "it stays in normal mode under the same writes")

            writing = false
            advance(2.minutes)

            val changedKeys = changed.map { "app:users:$it" }
            assertEquals(done.size, changed.size, "every invalidate ended")
            assertEquals(0, caches.pendingCount(), "no key is left pending")
            assertEquals(
                emptyList<String>(),
                changedKeys.filterNot { it in deletedAfterChange }.take(10),
                "every changed key was deleted from Valkey after its change",
            )
            assertEquals(
                emptyList<String>(),
                changedKeys.filter { l2.peek(it)?.let { bytes -> "old" in String(bytes) } == true }.take(10),
                "Valkey holds no old value of a changed key",
            )
            if (tiered) {
                val announced = hub.published.mapTo(HashSet()) { it.second }
                assertEquals(
                    emptyList<Long>(),
                    changed.filterNot { "me\nusers\n$it" in announced }.take(10),
                    "the notice of every changed key was published",
                )
            }
            val last = test.launch { changed.toList().forEach { read(it) } }
            test.runCurrent()
            assertTrue(last.isCompleted)
            assertEquals(emptyList<String>(), stale.take(10), "no old value of a changed key was served")
        }

        fun stop() {
            writing = false
            writer?.cancel()
            reader?.cancel()
            caches.close()
        }
    }

    /** A channel whose `PUBLISH` takes time. */
    private class SlowBus(
        private val inner: InvalidationBus,
        private val spend: suspend () -> Unit,
    ) : InvalidationBus by inner {
        override suspend fun publish(message: String) {
            spend()
            inner.publish(message)
        }
    }
}
