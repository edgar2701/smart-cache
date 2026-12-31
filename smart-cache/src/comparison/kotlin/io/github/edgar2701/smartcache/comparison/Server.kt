// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import io.github.edgar2701.smartcache.valkey.StandaloneValkey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.time.toJavaDuration

/** Runs [block] with a server of its own, and removes it afterwards. */
internal suspend fun <T> withServer(block: suspend (StandaloneValkey) -> T): T {
    val server = withContext(Dispatchers.IO) { StandaloneValkey.start() }
    try {
        withContext(Dispatchers.IO) { server.useDefaultFsync() }
        return block(server)
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { server.close() }
    }
}

/**
 * The test helper starts Valkey with `appendfsync always`, which is not Valkey's default and would make the figures
 * those of the disk. Call it after every start of the server.
 */
internal fun StandaloneValkey.useDefaultFsync() {
    val reply = cli("CONFIG", "SET", "appendfsync", "everysec")
    check(reply == "OK") { "CONFIG SET appendfsync failed: $reply" }
}

/** Runs [block] with [count] instances of [kind] that share a new prefix and [source], and closes them. */
internal suspend fun <T> withInstances(
    server: StandaloneValkey,
    kind: Kind,
    source: VersionedSource,
    count: Int = 1,
    block: suspend (List<Subject>) -> T,
): T {
    val config = server.config(requestTimeout = Parameters.REQUEST_TIMEOUT.toJavaDuration())
    val prefix = "compare-${UUID.randomUUID().toString().take(8)}"
    val instances = mutableListOf<Subject>()
    var failure: Throwable? = null
    try {
        repeat(count) { instances += withContext(Dispatchers.IO) { openSubject(kind, config, prefix, source) } }
        return block(instances)
    } catch (thrown: Throwable) {
        failure = thrown
        throw thrown
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { closeAll(instances, failure) }
    }
}

/**
 * Closes every instance, whether or not another one failed to close. What they throw goes with [failure] if there is
 * one, so as not to hide it; if not, the first is thrown, with the others.
 */
private fun closeAll(
    instances: List<Subject>,
    failure: Throwable?,
) {
    val failures = instances.mapNotNull { runCatching { it.close() }.exceptionOrNull() }
    if (failure != null) {
        failures.forEach(failure::addSuppressed)
    } else if (failures.isNotEmpty()) {
        failures.drop(1).forEach(failures.first()::addSuppressed)
        throw failures.first()
    }
}
