// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

/**
 * Base class of the exceptions the library throws itself.
 *
 * Messages are fixed text: they never contain keys, values or passwords. Errors raised by the source of truth
 * or by `write` reach the caller unwrapped and are not instances of this class.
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
