// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

/** One instance of something that is compared: a cache over the shared source. */
internal interface Subject : AutoCloseable {
    suspend fun get(key: Long): Item?

    /** Changes [key] in the source and takes it out of the cache; returns the new version. */
    suspend fun change(key: Long): Long
}

/**
 * A change that wrote [version] to the source and then threw: the caller gets an error, but later reads must not give
 * the value from before.
 */
internal class ChangeFailedAfterSource(
    val version: Long,
    cause: Throwable,
) : Exception(cause)
