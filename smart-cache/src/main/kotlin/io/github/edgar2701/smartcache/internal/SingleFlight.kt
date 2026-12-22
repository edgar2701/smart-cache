// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * One load per key and instance. The first caller starts it in [scope], which is the cache's own and not the caller's:
 * cancelling a caller only stops that caller from waiting. The rest wait for the same result, a value or an error
 * that they all receive as the very same instance (the result is held as data, so the coroutines library never
 * copies the exception).
 *
 * The deadline [loadTimeout] is enforced here and not inside the load: a source that blocks its thread never reaches a
 * suspension point, so it could not be cancelled, but its waiters and its key must be released all the same. When the
 * deadline expires, [onTimeout] runs first (the cache uses it to change the mark, so that the late load stores nothing),
 * then every waiter receives [timeoutError], the key is freed and the load is cancelled as far as it can be. The
 * deadline runs on [timerDispatcher] and only completes waiters and frees the key: it never calls the source or blocks.
 *
 * A [CancellationException] that the load throws while neither `close()` nor the deadline cancelled it comes from the
 * source itself, even when the source cancelled the load's own job. The waiters receive [sourceCancelledError] instead, with the original as its cause: a waiter that
 * rethrew a cancellation it did not suffer would stop as if it had been cancelled. A waiter whose own coroutine is
 * cancelled still gets its own cancellation, from `await`, and that changes nothing for the load or the others.
 */
internal class SingleFlight(
    private val scope: CoroutineScope,
    private val loadTimeout: Duration,
    private val timerDispatcher: CoroutineDispatcher,
    private val onTimeout: (key: String) -> Unit,
    private val timeoutError: () -> Throwable,
    private val closedError: () -> Throwable,
    private val sourceCancelledError: (CancellationException) -> Throwable,
) {
    private sealed interface Outcome {
        class Value(
            val value: Any?,
        ) : Outcome

        class Failure(
            val error: Throwable,
        ) : Outcome
    }

    private class Flight {
        val outcome = CompletableDeferred<Outcome>()
    }

    private val flights = ConcurrentHashMap<String, Flight>()

    /** Whether [scope], shared by every load, was cancelled: only `close()` does that. Not the scope of one load. */
    private val cacheClosed: Boolean get() = !scope.isActive

    /** Number of loads in flight. */
    val size: Int get() = flights.size

    suspend fun join(
        key: String,
        load: suspend () -> Any?,
    ): Any? {
        val fresh = Flight()
        val flight = flights.putIfAbsent(key, fresh) ?: fresh.also { start(key, it, load) }
        return when (val outcome = flight.outcome.await()) {
            is Outcome.Value -> outcome.value
            is Outcome.Failure -> throw outcome.error
        }
    }

    /** Detaches the load in flight of [key], if any: later readers start their own. The detached load keeps running. */
    fun forget(key: String) {
        flights.remove(key)
    }

    private fun start(
        key: String,
        flight: Flight,
        load: suspend () -> Any?,
    ) {
        val job =
            scope.launch {
                val outcome =
                    try {
                        Outcome.Value(load())
                    } catch (failure: Throwable) {
                        Outcome.Failure(
                            when {
                                failure !is CancellationException -> failure

                                // The library cancelled every load: `close()`. Waiters must not mistake it for their own.
                                cacheClosed -> closedError()

                                // The library cancelled this load: the timer of `loadTimeout`, which completed the flight
                                // before cancelling it. `finish` below keeps that answer and discards this one.
                                flight.outcome.isCompleted -> failure

                                // The library did not cancel the load: the source did (a `withTimeout` inside it, or a
                                // cancel of its own job). Thrown as is, each waiter would take it for its own cancellation.
                                else -> sourceCancelledError(failure)
                            },
                        )
                    }
                finish(key, flight, outcome)
            }
        val timer =
            // Not on the dispatcher of the loads: if blocked sources fill it, nothing there could run this.
            scope.launch(timerDispatcher) {
                delay(loadTimeout)
                if (!flight.outcome.isCompleted) {
                    onTimeout(key)
                    if (finish(key, flight, Outcome.Failure(timeoutError()))) job.cancel()
                }
            }
        job.invokeOnCompletion {
            timer.cancel()
            // A load cancelled before it ran never reaches `finish`.
            if (!flight.outcome.isCompleted) finish(key, flight, Outcome.Failure(closedError()))
        }
    }

    /** Frees the key (only if it still holds [flight]) and completes the waiters. `false` if it was already complete. */
    private fun finish(
        key: String,
        flight: Flight,
        outcome: Outcome,
    ): Boolean {
        flights.remove(key, flight)
        return flight.outcome.complete(outcome)
    }
}
