// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

/** What each instance does in [readAndChange]; without [changePause] there are no changes. */
internal data class Workload(
    val keys: Int,
    val readersPerInstance: Int,
    val readPause: Duration,
    val changePause: Duration?,
    val duration: Duration,
)

/**
 * What happened: the reads and changes that succeeded, the [errors], the old reads with the age of the oldest one, the
 * time of the slowest operation, the start of the last old read and the median time of the reads that succeeded (zero
 * without any). Times in the units of the clock.
 */
internal data class Observed(
    val reads: Long,
    val changes: Long,
    val oldReads: Long,
    val oldestAge: Long,
    val errors: Long,
    val slowest: Long,
    val lastOldReadAt: Long? = null,
    val medianRead: Long = 0,
)

/** What is counted of the operations that started in one phase. */
private class Tally {
    val reads = AtomicLong()
    val changes = AtomicLong()
    val oldReads = AtomicLong()
    val oldestAge = AtomicLong()
    val errors = AtomicLong()
    val slowest = AtomicLong()
    val lastOldReadAt = AtomicLong(NEVER)

    fun observed(readTimes: LongArray) =
        Observed(
            reads.get(),
            changes.get(),
            oldReads.get(),
            oldestAge.get(),
            errors.get(),
            slowest.get(),
            lastOldReadAt.get().takeIf { it != NEVER },
            if (readTimes.isEmpty()) 0 else percentile(readTimes, 50.0),
        )

    companion object {
        const val NEVER = Long.MIN_VALUE
    }
}

/** [readAndChangeInPhases] with a single phase that lasts the duration of the workload. */
internal suspend fun readAndChange(
    instances: List<Subject>,
    workload: Workload,
    clock: () -> Long,
    oldValues: OldValues = OldValues(clock),
): Observed = readAndChangeInPhases(instances, workload, clock, listOf({ delay(workload.duration) }), oldValues).single()

/**
 * Each instance has its readers and, with a change pause, one writer, all on keys chosen at random. They do not stop
 * between phases: the [phases] run one after another beside them, and when the last one returns no operation starts any
 * more; what is under way then is finished. Returns what happened to the operations that started in each phase. A
 * failed operation is counted and the run goes on. The duration of the [workload] is not used.
 */
internal suspend fun readAndChangeInPhases(
    instances: List<Subject>,
    workload: Workload,
    clock: () -> Long,
    phases: List<suspend () -> Unit>,
    oldValues: OldValues = OldValues(clock),
): List<Observed> {
    val tallies = List(phases.size) { Tally() }
    // The read latencies of every reader, one for each phase.
    val readTimes = List(instances.size * workload.readersPerInstance) { List(phases.size) { Latencies() } }
    val current = AtomicInteger()

    suspend fun repeatedly(
        pause: Duration,
        operation: suspend (key: Long, startedAt: Long, phase: Int) -> Unit,
    ) {
        while (true) {
            val phase = current.get()
            if (phase >= phases.size) break
            val tally = tallies[phase]
            val key = ThreadLocalRandom.current().nextLong(workload.keys.toLong())
            val startedAt = clock()
            try {
                operation(key, startedAt, phase)
            } catch (failure: CancellationException) {
                // A timeout inside the operation is its failure; the cancellation of the caller ends the run.
                currentCoroutineContext().ensureActive()
                tally.errors.incrementAndGet()
            } catch (failure: Exception) {
                tally.errors.incrementAndGet()
            }
            tally.slowest.accumulateAndGet(clock() - startedAt, ::maxOf)
            delay(pause)
        }
    }

    coroutineScope {
        var reader = 0
        for (instance in instances) {
            workload.changePause?.let { pause ->
                launch {
                    repeatedly(pause) { key, _, phase ->
                        try {
                            oldValues.changeReturned(key, instance.change(key))
                            tallies[phase].changes.incrementAndGet()
                        } catch (failure: ChangeFailedAfterSource) {
                            oldValues.changeReturned(key, failure.version)
                            throw failure
                        }
                    }
                }
            }
            repeat(workload.readersPerInstance) {
                val own = readTimes[reader++]
                launch {
                    repeatedly(workload.readPause) { key, startedAt, phase ->
                        val item = instance.get(key)
                        own[phase].add(clock() - startedAt)
                        val tally = tallies[phase]
                        tally.reads.incrementAndGet()
                        val age = item?.let { oldValues.ageOfRead(key, startedAt, it.version) }
                        if (age != null) {
                            tally.oldReads.incrementAndGet()
                            tally.oldestAge.accumulateAndGet(age, ::maxOf)
                            tally.lastOldReadAt.accumulateAndGet(startedAt, ::maxOf)
                        }
                    }
                }
            }
        }
        phases.forEachIndexed { index, phase ->
            current.set(index)
            phase()
        }
        current.set(phases.size)
    }
    return tallies.mapIndexed { phase, tally ->
        tally.observed(if (readTimes.isEmpty()) LongArray(0) else Latencies.merged(readTimes.map { it[phase] }))
    }
}
