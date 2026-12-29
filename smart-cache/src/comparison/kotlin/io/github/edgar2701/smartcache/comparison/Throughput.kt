// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import io.github.edgar2701.smartcache.valkey.StandaloneValkey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ThreadLocalRandom
import kotlin.time.Duration

private fun source() = VersionedSource(Duration.ZERO, Parameters.SOURCE_ADMITS, Parameters.PAYLOAD_BYTES)

private fun randomKey(keys: Int): Long = ThreadLocalRandom.current().nextLong(keys.toLong())

private suspend fun loadAll(subject: Subject) {
    coroutineScope {
        repeat(Parameters.KEYS) { key ->
            launch(Dispatchers.Default) { checkNotNull(subject.get(key.toLong())) }
        }
    }
}

/** Repeated reads of keys that are all loaded. */
internal suspend fun reads(
    server: StandaloneValkey,
    kind: Kind,
): List<Measured> {
    val source = source()
    return withInstances(server, kind, source) { (subject) ->
        loadAll(subject)
        Parameters.CALLERS.map { callers ->
            val figures =
                closedLoop(callers, betweenThem = source::resetCalls) {
                    checkNotNull(subject.get(randomKey(Parameters.KEYS)))
                }
            // Hit rate 100 %: a call to the source would mean that something else was measured.
            check(source.calls == 0L) { "${kind.label}: ${source.calls} calls to the source while reading loaded keys" }
            Measured("callers: $callers", figures)
        }
    }
}

/** Repeated changes, on many keys or on a single one. */
internal suspend fun changes(
    server: StandaloneValkey,
    kind: Kind,
): List<Measured> =
    withInstances(server, kind, source()) { (subject) ->
        listOf(Parameters.KEYS, 1).flatMap { keys ->
            Parameters.CALLERS.map { callers ->
                Measured("callers: $callers, keys: ${grouped(keys)}", closedLoop(callers) { subject.change(randomKey(keys)) })
            }
        }
    }
