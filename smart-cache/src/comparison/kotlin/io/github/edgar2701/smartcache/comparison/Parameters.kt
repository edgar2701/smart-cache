// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Every fixed number of the comparison. [describe] is printed with the results. */
internal object Parameters {
    const val RUNS = 3
    const val PAYLOAD_BYTES = 1_024
    val TTL = 10.minutes
    val REQUEST_TIMEOUT = 1.seconds
    const val SOURCE_ADMITS = 50

    const val KEYS = 1_000
    val CALLERS = listOf(1, 64)
    val WARM_UP = 1.seconds
    val MEASURED = 3.seconds

    const val SIMULTANEOUS_READS = 1_000
    const val MISSING_KEYS = 5
    val MISSING_SOURCE_DELAY = 50.milliseconds

    const val INSTANCES = 2
    const val READERS = 16
    val SOURCE_DELAY = 5.milliseconds

    const val SHARED_KEYS = 100
    val SHARED_READ_PAUSE = 2.milliseconds
    val SHARED_CHANGE_PAUSE = 10.milliseconds
    val SHARED_MEASURED = 8.seconds

    val OUTAGE_READ_PAUSE = 5.milliseconds
    val OUTAGE_CHANGE_PAUSE = 20.milliseconds
    val HEALTHY = 2.seconds
    val DOWN = 10.seconds
    val BACK = 12.seconds

    fun describe(): String =
        """
        - Every scenario: $RUNS runs, the order of the three subjects rotating; a new Valkey server and new instances for each subject and run. Value: a version and a payload of ${grouped(
            PAYLOAD_BYTES,
        )} bytes, encoded with ProtoBuf. TTL ${text(
            TTL,
        )}. Request timeout ${text(
            REQUEST_TIMEOUT,
        )}. The source admits $SOURCE_ADMITS calls at once. Keys chosen uniformly at random. Library options at their defaults apart from the TTL.
        - Valkey: one server in Docker on the same machine, no real network, `appendonly yes`, `appendfsync everysec`, no TLS.
        - `reads`: ${grouped(
            KEYS,
        )} keys, all loaded before measuring (hit rate 100 %); callers ${CALLERS.joinToString(
            " and ",
        )} in a closed loop; ${text(WARM_UP)} of warm-up, ${text(MEASURED)} measured.
        - `changes`: as `reads`, each operation a change (the source takes no time), on ${grouped(
            KEYS,
        )} keys or on a single one. The keys are not loaded: they are not in Valkey.
        - `missing`: ${grouped(
            SIMULTANEOUS_READS,
        )} simultaneous reads of a missing key, source of ${text(
            MISSING_SOURCE_DELAY,
        )}; 1 warm-up key and $MISSING_KEYS measured keys per run (the figure of a run is the median of its keys).
        - `two-instances`: $INSTANCES instances, $SHARED_KEYS keys, $READERS readers per instance with a pause of ${text(
            SHARED_READ_PAUSE,
        )}, a writer per instance with a pause of ${text(
            SHARED_CHANGE_PAUSE,
        )}, source of ${text(SOURCE_DELAY)}, ${text(SHARED_MEASURED)} after ${text(WARM_UP)} of warm-up.
        - `paused` and `stopped`: $INSTANCES instances, ${grouped(
            KEYS,
        )} keys, $READERS readers per instance with a pause of ${text(
            OUTAGE_READ_PAUSE,
        )}, a writer per instance with a pause of ${text(
            OUTAGE_CHANGE_PAUSE,
        )}, source of ${text(
            SOURCE_DELAY,
        )}. One load that the outage does not interrupt, in five phases: ${text(
            HEALTHY,
        )} healthy; "going down", while Valkey is paused (`docker pause`) or stopped (`docker stop`); ${text(
            DOWN,
        )} "down", after that command returns and, in `stopped`, the ports of the server refuse connections; "returning", while the command that brings it back runs (`docker unpause`, or a start with its data); and ${text(
            BACK,
        )} "back". The results have two cases, "down" and "back", with the same columns, each for the phase of its name. The reads of "going down" and "returning" are in neither case, because Valkey may still, or already, answer during them. In the case "down", "errors" also counts those of "going down" and of operations that started healthy, and "slowest operation" covers "going down" and "down". In the case "back", "errors" and "slowest operation" cover "returning" and "back". Calls to the source are counted when they are made, the rest by the phase in which the operation started. "last old read started after" counts from the start of the phase of the case; "still at the end" means that it started in the last second of that phase. No column counts the changes of the outage; their errors and times do count in the "errors" and "slowest operation" columns.
        - A reader or a writer waits for its answer, and then its pause, before its next operation, so a slow subject does fewer reads: compare the calls to the source per read, not only the calls.
        - An old read: it started after a change of its key had returned and gave an earlier version.
        - "oldest age": how long the value of an old read had been old when the read started, counted from the first newer change that returned (in `paused` and `stopped`, that change may have been made before the phase). The column gives the oldest one.
        """.trimIndent()
}

/** [number] with its thousands separated. */
internal fun grouped(number: Int): String = String.format(Locale.ROOT, "%,d", number)

private fun text(duration: Duration): String {
    val millis = duration.inWholeMilliseconds
    return when {
        millis % 60_000 == 0L -> "${millis / 60_000} min"
        millis % 1_000 == 0L -> "${millis / 1_000} s"
        else -> "${grouped(millis.toInt())} ms"
    }
}
