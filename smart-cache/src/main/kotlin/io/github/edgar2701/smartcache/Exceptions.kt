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
 * Its subclasses are [LoadTimeoutException] and [InvalidationFailedException].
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
 * Thrown by `write` and `writeAll` of `remote` and `tiered` when the block completed but Valkey refused to delete a key
 * (permissions or data). **The source of truth has already been written**: do not run the write again as if it had
 * failed. Valkey can keep the old value of the key until `ttl`. The library tries to delete it again in the background,
 * and other instances can serve the old value until Valkey accepts that deletion, or until `ttl` at most (plus their
 * `localTtl`); this instance does not read the key from Valkey meanwhile. [SmartCache.write] explains the retries and
 * their limit.
 *
 * A `write` inside the block of another throws it too, and then the outer block did not complete: check that yours did.
 *
 * It does not carry the result of the block: keep it inside the block if you need it. When the block itself fails or is
 * cancelled, its own error reaches the caller, with the failure of the invalidation as a suppressed exception.
 */
public class InvalidationFailedException(
    message: String,
) : SmartCacheException(message)
