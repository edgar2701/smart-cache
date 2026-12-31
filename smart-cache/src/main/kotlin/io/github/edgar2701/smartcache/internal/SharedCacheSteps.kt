// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.LoadTimeoutException
import io.github.edgar2701.smartcache.SmartCacheException
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.atomic.AtomicBoolean

/** What a closed instance throws. Used by [io.github.edgar2701.smartcache.SmartCaches] and both caches. */
internal fun closedException() = IllegalStateException("SmartCaches is closed")

/** The single flight of a cache. Used by [DefaultSmartCache] and [RemoteSmartCache]. */
internal fun singleFlight(
    scope: CoroutineScope,
    options: ResolvedOptions,
    runtime: CacheRuntime,
) = SingleFlight(
    scope,
    loadTimeout = options.loadTimeout,
    timerDispatcher = runtime.timerDispatcher,
    timeoutError = { LoadTimeoutException("The load did not finish within loadTimeout") },
    closedError = ::closedException,
    sourceCancelledError = { cancellation ->
        SmartCacheException("The source of truth threw a CancellationException while the load was active", cancellation)
    },
    afterJoin = runtime.checkpoints.afterJoin,
)

/**
 * The text of [key], checked: the instance must be open before [keyFunction] runs. Used by [DefaultSmartCache] and
 * [RemoteSmartCache].
 */
internal fun <K : Any> encodeKey(
    key: K,
    keyFunction: (K) -> String,
    closed: AtomicBoolean,
): String {
    if (closed.get()) throw closedException()
    val encoded = keyFunction(key)
    requireValidKeyText(encoded)
    return encoded
}

/**
 * Checks the text of a key before anything else runs: not empty, and no lone UTF-16 surrogate (a high one not followed
 * by a low one, or a low one not preceded by a high one). In UTF-8 a lone surrogate becomes `?`, so two different keys
 * would share one entry in Valkey. The messages are fixed text: they never hold the key.
 */
internal fun requireValidKeyText(encoded: String) {
    require(encoded.isNotEmpty()) { "A key cannot be converted to an empty text" }
    var i = 0
    while (i < encoded.length) {
        val c = encoded[i]
        if (Character.isHighSurrogate(c) && i + 1 < encoded.length && Character.isLowSurrogate(encoded[i + 1])) {
            i += 2
            continue
        }
        require(!Character.isSurrogate(c)) { "A key cannot contain an unpaired UTF-16 surrogate" }
        i++
    }
}

/**
 * The key in Valkey of [encoded] in [cache]: `prefix:cache:key` (no braces: no cluster hash tags). [keyPrefix] is
 * `prefix:`. Used by [RemoteSmartCache] and [OutageMode], which must name the same key.
 */
internal fun l2Key(
    keyPrefix: String,
    cache: String,
    encoded: String,
): String = "$keyPrefix$cache:$encoded"

/**
 * The body of `write`. Used by [DefaultSmartCache] and [RemoteSmartCache]. Every key is encoded before [block] runs, and
 * invalidated after it even if it failed. [invalidateAll] returns its failures in key order. If [block] failed, they are
 * suppressed in its failure, [combined]; once [block] completed, what [completedFailure] makes of them is thrown, and
 * `null` returns the result.
 */
internal suspend fun <K, R> writeThenInvalidate(
    key: K,
    otherKeys: Array<out K>,
    encode: (K) -> String,
    block: suspend () -> R,
    invalidateAll: suspend (List<String>) -> List<Throwable>,
    completedFailure: (List<Throwable>) -> Throwable? = ::combined,
): R {
    val encoded = ArrayList<String>(1 + otherKeys.size)
    encoded += encode(key)
    otherKeys.mapTo(encoded) { encode(it) }
    val result =
        try {
            block()
        } catch (failure: Throwable) {
            // The write may have been applied even if it failed or was cancelled: invalidate anyway.
            combined(invalidateAll(encoded))?.let { firstWithSuppressed(failure, it) }
            throw failure
        }
    completedFailure(invalidateAll(encoded))?.let { throw it }
    return result
}

/** The first of [failures], with the rest suppressed in it, or `null` if there is none. */
internal fun combined(failures: List<Throwable>): Throwable? {
    var first: Throwable? = null
    for (failure in failures) first = firstWithSuppressed(first, failure)
    return first
}

/**
 * The failure to keep: [first], with [error] suppressed (never itself), or [error] if there was none. Used by
 * [writeThenInvalidate], [combined] and the invalidation of `write` in `remote` and `tiered`.
 */
internal fun firstWithSuppressed(
    first: Throwable?,
    error: Throwable,
): Throwable {
    if (first == null) return error
    if (first !== error) first.addSuppressed(error)
    return first
}
