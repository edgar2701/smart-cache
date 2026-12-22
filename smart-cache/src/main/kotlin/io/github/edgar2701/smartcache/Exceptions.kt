// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

/**
 * Base class of the exceptions the library throws itself.
 *
 * Messages are fixed text: they never contain keys, values or passwords. Errors raised by the source of truth
 * or by `write` reach the caller unwrapped and are not instances of this class, with one exception: a
 * `CancellationException` thrown by the source that does not come from `close()` or `loadTimeout` (a `withTimeout`
 * inside the source, or a source that cancels its own load) arrives as a `SmartCacheException` whose `cause` is that
 * exception, so that the caller does not take it for a cancellation of its own. A cancellation of the caller itself
 * is never wrapped, and neither is anything the `write` block throws, since that block runs in the caller's coroutine.
 */
public open class SmartCacheException
    @JvmOverloads
    constructor(
        message: String,
        cause: Throwable? = null,
    ) : RuntimeException(message, cause)

/** A load from the source of truth did not finish within `loadTimeout`. */
public class LoadTimeoutException(
    message: String,
) : SmartCacheException(message)
