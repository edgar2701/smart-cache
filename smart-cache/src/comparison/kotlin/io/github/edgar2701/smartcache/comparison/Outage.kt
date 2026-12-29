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
 * runs; down; returning, while the command that brings it back runs; and back. Going down and returning have no columns
 * of their own, because Valkey may still, or already, answer during them. The errors of healthy (of operations the outage cut off) and of the first are added to those of
 * down and its slowest operation counts for the outage, as the operations it cuts off start there; the errors of the
 * second are added to those of back.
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
            var callsAtDown = 0L
            var callsAtReturning = 0L
            var backAt = 0L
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
                            callsAtDown = source.calls
                            delay(Parameters.DOWN)
                        },
                        {
                            callsAtReturning = source.calls
                            withContext(Dispatchers.IO) { back() }
                        },
                        {
                            backAt = System.nanoTime()
                            delay(Parameters.BACK)
                        },
                    ),
                )
            val callsDuring = callsAtReturning - callsAtDown
            listOf(
                Measured(
                    "",
                    listOf(
                        count("down: reads", during.reads),
                        time("down: reads, p50", during.medianRead),
                        count("down: errors", healthy.errors + goingDown.errors + during.errors),
                        time("going down and down: slowest operation", maxOf(goingDown.slowest, during.slowest)),
                        count("down: calls to the source", callsDuring),
                        Figure("down: calls to the source per read", callsDuring.toDouble() / during.reads, Format.RATIO),
                        count("down: old reads", during.oldReads),
                        count("back: errors", returning.errors + after.errors),
                        time("back: slowest operation", maxOf(returning.slowest, after.slowest)),
                        count("back: old reads", after.oldReads),
                        Figure("back: last old read started after", lastOldRead(after, backAt), Format.SINCE),
                    ),
                ),
            )
        }
    }
}

private fun lastOldRead(
    after: Observed,
    backAt: Long,
): Double {
    // A read may start between the border and the taking of its time.
    val since = ((after.lastOldReadAt ?: return NEVER) - backAt).coerceAtLeast(0)
    return if (since >= (Parameters.BACK - 1.seconds).inWholeNanoseconds) ONGOING else since.toDouble()
}
