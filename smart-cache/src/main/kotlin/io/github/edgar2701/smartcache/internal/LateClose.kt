// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Waits at most [timeout] for [future]. If the wait ends without a result (the deadline, or an interrupt), a result that
 * arrives later is handed to [close] instead of leaking: `CompletableFuture.cancel` does not stop the work behind the
 * future, so a client that finishes connecting after the deadline would stay open for ever.
 *
 * The handler never throws. If [close] fails, the log gets a warning with the class name of the failure and nothing
 * else: no message, no value.
 *
 * @throws TimeoutException when [timeout] passes.
 * @throws InterruptedException when the thread is interrupted while it waits (its flag stays set).
 * @throws ExecutionException when the future fails; it has nothing to close.
 */
internal fun <T> awaitOrCloseLate(
    future: CompletableFuture<out T>,
    timeout: Duration,
    close: (T) -> Unit,
    logger: System.Logger = System.getLogger(CacheRuntime.LOGGER_NAME),
): T {
    try {
        return future.get(timeout.toNanos(), TimeUnit.NANOSECONDS)
    } catch (failure: TimeoutException) {
        closeWhenItArrives(future, close, logger)
        throw failure
    } catch (failure: InterruptedException) {
        Thread.currentThread().interrupt()
        closeWhenItArrives(future, close, logger)
        throw failure
    }
}

private fun <T> closeWhenItArrives(
    future: CompletableFuture<out T>,
    close: (T) -> Unit,
    logger: System.Logger,
) {
    future.whenComplete { late, failure ->
        if (failure == null && late != null) {
            try {
                close(late)
            } catch (error: Exception) {
                logger.log(
                    System.Logger.Level.WARNING,
                    "Closing a client that connected after the deadline failed: ${error.javaClass.simpleName}",
                )
            }
        }
    }
}
