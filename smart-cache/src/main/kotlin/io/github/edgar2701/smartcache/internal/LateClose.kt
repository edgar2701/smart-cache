// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import java.time.Duration
import java.util.concurrent.CompletableFuture

/** Skeleton, task 4 fix round 2. */
internal fun <T> awaitOrCloseLate(
    future: CompletableFuture<out T>,
    timeout: Duration,
    close: (T) -> Unit,
    logger: System.Logger = System.getLogger(CacheRuntime.LOGGER_NAME),
): T = TODO("fix round 2")
