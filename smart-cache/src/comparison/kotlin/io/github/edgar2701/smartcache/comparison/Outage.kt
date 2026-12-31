// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import io.github.edgar2701.smartcache.valkey.StandaloneValkey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Its duration is that of the phases.
private fun workload() =
    Workload(
        keys = Parameters.KEYS,
        readersPerInstance = Parameters.READERS,
        readPause = Parameters.OUTAGE_READ_PAUSE,
        changePause = Parameters.OUTAGE_CHANGE_PAUSE,
        duration = Duration.ZERO,
    )

/** Valkey frozen: the connections stay open and nothing answers. */
internal suspend fun paused(
    server: StandaloneValkey,
    kind: Kind,
): List<Measured> = outage(server, kind, down = { server.pause() }, back = { server.unpause() })

/** Valkey stopped, and started again with its data. */
internal suspend fun stopped(
    server: StandaloneValkey,
    kind: Kind,
): List<Measured> =
    outage(
        server,
        kind,
        down = { server.stop() },
        back = {
            server.restart()
            server.useDefaultFsync()
        },
    )

/**
 * One load that nothing interrupts, over five phases: healthy; going down, while the command that takes Valkey down
 * runs; down; returning, while the command that brings it back runs; and back. The result has two cases with the same
 * figures, "down" and "back", for the phases of those names. Going down and returning have no case of their own, because
 * Valkey may still, or already, answer during them. The errors of healthy (of operations the outage cut off) and of
 * going down are added to those of down, and the slowest operation of going down counts for down, as the operations the
 * outage cuts off start there; the errors and the slowest operation of returning count for back.
 */
private suspend fun outage(
    server: StandaloneValkey,
    kind: Kind,
    down: () -> Unit,
    back: () -> Unit,
): List<Measured> {
    val warnings = Logs.warnings
    val source = VersionedSource(Parameters.SOURCE_DELAY, Parameters.SOURCE_ADMITS, Parameters.PAYLOAD_BYTES)
    return withInstances(server, kind, source, Parameters.INSTANCES) { instances ->
        withContext(Dispatchers.Default) {
            var downAt = 0L
            var callsAtDown = 0L
            var callsAtReturning = 0L
            var backAt = 0L
            var callsAtBack = 0L
            var callsAtEnd = 0L
            val (healthy, goingDown, during, returning, after) =
                readAndChangeInPhases(
                    instances,
                    workload(),
                    System::nanoTime,
                    listOf(
                        {
                            delay(Parameters.HEALTHY)
                            // Here, before Valkey goes down: what this load does from now on may fail or be slow.
                            checkNoWarnings(warnings, "${kind.label}, healthy phase")
                        },
                        {
                            withContext(Dispatchers.IO) { down() }
                        },
                        {
                            downAt = System.nanoTime()
                            callsAtDown = source.calls
                            delay(Parameters.DOWN)
                        },
                        {
                            callsAtReturning = source.calls
                            withContext(Dispatchers.IO) { back() }
                        },
                        {
                            backAt = System.nanoTime()
                            callsAtBack = source.calls
                            delay(Parameters.BACK)
                            callsAtEnd = source.calls
                        },
                    ),
                )
            listOf(
                measured(
                    case = "down",
                    phase = during,
                    errors = healthy.errors + goingDown.errors + during.errors,
                    slowest = maxOf(goingDown.slowest, during.slowest),
                    calls = callsAtReturning - callsAtDown,
                    startedAt = downAt,
                    lasts = Parameters.DOWN,
                ),
                measured(
                    case = "back",
                    phase = after,
                    errors = returning.errors + after.errors,
                    slowest = maxOf(returning.slowest, after.slowest),
                    calls = callsAtEnd - callsAtBack,
                    startedAt = backAt,
                    lasts = Parameters.BACK,
                ),
            )
        }
    }
}

/**
 * The figures of one case: those of [phase], with the [errors] and the [slowest] operation that count for it, the
 * [calls] to the source made during it, and when it [startedAt] and how long it [lasts].
 */
private fun measured(
    case: String,
    phase: Observed,
    errors: Long,
    slowest: Long,
    calls: Long,
    startedAt: Long,
    lasts: Duration,
) = Measured(
    case,
    listOf(
        count("reads", phase.reads),
        time("reads, p50", phase.medianRead),
        count("errors", errors),
        time("slowest operation", slowest),
        count("calls to the source", calls),
        Figure("calls to the source per read", calls.toDouble() / phase.reads, Format.RATIO),
        count("old reads", phase.oldReads),
        Figure("old reads, % of reads", 100.0 * phase.oldReads / phase.reads, Format.PERCENT),
        time("oldest age", phase.oldestAge),
        Figure("last old read started after", lastOldRead(phase, startedAt, lasts), Format.SINCE),
    ),
)

private fun lastOldRead(
    phase: Observed,
    startedAt: Long,
    lasts: Duration,
): Double {
    // A read may start between the border and the taking of its time.
    val since = ((phase.lastOldReadAt ?: return NEVER) - startedAt).coerceAtLeast(0)
    return if (since >= (lasts - 1.seconds).inWholeNanoseconds) ONGOING else since.toDouble()
}
