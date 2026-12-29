// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import io.github.edgar2701.smartcache.valkey.StandaloneValkey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SHARED =
    Workload(
        keys = Parameters.SHARED_KEYS,
        readersPerInstance = Parameters.READERS,
        readPause = Parameters.SHARED_READ_PAUSE,
        changePause = Parameters.SHARED_CHANGE_PAUSE,
        duration = Parameters.SHARED_MEASURED,
    )

private suspend fun <T> withSharingInstances(
    server: StandaloneValkey,
    kind: Kind,
    block: suspend (List<Subject>) -> T,
): T {
    val source = VersionedSource(Parameters.SOURCE_DELAY, Parameters.SOURCE_ADMITS, Parameters.PAYLOAD_BYTES)
    return withInstances(server, kind, source, Parameters.INSTANCES) { instances ->
        withContext(Dispatchers.Default) { block(instances) }
    }
}

/** The check of the program itself: without changes there can be no old reads. */
internal suspend fun checkNoOldReadsWithoutChanges() {
    for (kind in Kind.entries) {
        val observed =
            withServer { server ->
                healthy("self-check, ${kind.label}") {
                    withSharingInstances(server, kind) { instances ->
                        val unchanged = SHARED.copy(changePause = null, duration = Parameters.WARM_UP)
                        readAndChange(instances, unchanged, System::nanoTime)
                    }
                }
            }
        check(observed.reads > 0 && observed.oldReads == 0L && observed.errors == 0L) {
            "self-check failed for ${kind.label}, without changes: $observed"
        }
        println("self-check without changes, ${kind.label}: ${observed.reads} reads, 0 old")
    }
}

/** Two instances that read and change the same keys. */
internal suspend fun twoInstances(
    server: StandaloneValkey,
    kind: Kind,
): List<Measured> =
    withSharingInstances(server, kind) { instances ->
        val oldValues = OldValues(System::nanoTime)
        readAndChange(instances, SHARED.copy(duration = Parameters.WARM_UP), System::nanoTime, oldValues)
        val seen = readAndChange(instances, SHARED, System::nanoTime, oldValues)
        listOf(
            Measured(
                "",
                listOf(
                    count("reads", seen.reads),
                    count("changes", seen.changes),
                    count("old reads", seen.oldReads),
                    Figure("old reads, % of reads", 100.0 * seen.oldReads / seen.reads, Format.PERCENT),
                    time("oldest age", seen.oldestAge),
                    count("errors", seen.errors),
                ),
            ),
        )
    }
