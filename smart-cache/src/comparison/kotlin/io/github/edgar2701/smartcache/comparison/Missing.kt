// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import io.github.edgar2701.smartcache.valkey.StandaloneValkey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Many simultaneous reads of a key that nothing has yet. */
internal suspend fun missing(
    server: StandaloneValkey,
    kind: Kind,
): List<Measured> {
    val source = VersionedSource(Parameters.MISSING_SOURCE_DELAY, Parameters.SOURCE_ADMITS, Parameters.PAYLOAD_BYTES)
    return withInstances(server, kind, source) { (subject) ->
        readAtOnce(subject, key = 0)
        val perKey =
            (1L..Parameters.MISSING_KEYS).map { key ->
                source.resetCalls()
                val start = System.nanoTime()
                readAtOnce(subject, key)
                val nanos = System.nanoTime() - start
                source.calls to nanos
            }
        val calls = perKey.map { it.first }.sorted().toLongArray()
        val nanos = perKey.map { it.second }.sorted().toLongArray()
        listOf(
            Measured(
                "",
                listOf(
                    count("calls to the source per key", percentile(calls, 50.0)),
                    time("until all have the value", percentile(nanos, 50.0)),
                ),
            ),
        )
    }
}

private suspend fun readAtOnce(
    subject: Subject,
    key: Long,
) {
    coroutineScope {
        List(Parameters.SIMULTANEOUS_READS) { async(Dispatchers.Default) { checkNotNull(subject.get(key)) } }.awaitAll()
    }
}
