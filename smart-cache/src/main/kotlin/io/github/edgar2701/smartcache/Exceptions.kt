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
 *
 * `put` and `invalidate` of `remote` and `tiered` throw it when Valkey refuses the order. `write` and `writeAll` do not
 * throw it for a refusal once their block completed; if the block failed, it is added to that error as suppressed.
 *
 * Its subclasses are [LoadTimeoutException] and the deprecated [InvalidationFailedException].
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

/**
 * No longer thrown, and removed in 1.0. `write` and `writeAll` of `remote` and `tiered` now return the result of their
 * block when Valkey refuses to delete a key: [SmartCacheListener.onRefusedChanges] and the log tell of it.
 * [SmartCache.write] explains what happens to the key.
 */
@Deprecated(
    "No longer thrown: write and writeAll return the result of the block when Valkey refuses to delete a key. " +
        "Use SmartCacheListener.onRefusedChanges to hear of it.",
    level = DeprecationLevel.WARNING,
)
public class InvalidationFailedException(
    message: String,
) : SmartCacheException(message)
