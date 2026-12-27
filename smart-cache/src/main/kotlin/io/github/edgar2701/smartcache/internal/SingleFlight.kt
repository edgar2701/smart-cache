// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * What a load uses to bound its call to the source: [around] arms the deadline of `loadTimeout`, runs [block] and disarms
 * it. Only the call to the source goes inside. If the deadline expires, `onTimeout` runs before the waiters are released:
 * the load uses it to end its own mark, and no other, so that it stores nothing when its source answers late.
 */
internal class SourceDeadline(
    private val arm: (onTimeout: () -> Unit) -> Job,
) {
    suspend fun <T> around(
        onTimeout: () -> Unit,
        block: suspend () -> T,
    ): T {
        val timer = arm(onTimeout)
        try {
            return block()
        } finally {
            // A cancelled timer leaves the queue of the timer thread at once (removeOnCancelPolicy).
            timer.cancel()
        }
    }
}

/**
 * One load per key and instance. The first caller starts it in [scope], which is the cache's own and not the caller's:
 * cancelling a caller only stops that caller from waiting. The rest wait for the same result, a value or an error
 * that they all receive as the very same instance (the result is held as data, so the coroutines library never
 * copies the exception).
 *
 * The deadline [loadTimeout] measures only the query to the source of truth: the load arms it right before it calls the
 * source and disarms it when the source returns or throws ([SourceDeadline.around]). Reading or writing L2 is not part
 * of it; GLIDE's `requestTimeout` bounds those. The deadline is enforced here and not inside the load: a source that
 * blocks its thread never reaches a suspension point, so it could not be cancelled, but its waiters and its key must be
 * released all the same. When the deadline expires, the `onTimeout` given to [SourceDeadline.around] runs first,
 * then every waiter receives [timeoutError], the key is freed and the load is cancelled as far as it can be. The
 * deadline runs on [timerDispatcher] and only completes waiters and frees the key: it never calls the source or blocks.
 *
 * A [CancellationException] that the load throws and that does not come from `close()` or the deadline comes from the
 * source itself, also when the source cancelled the load's own job. The waiters receive [sourceCancelledError]
 * instead, with the original as its cause: a waiter that rethrew a cancellation it did not suffer would stop as if it
 * had been cancelled. A waiter whose own coroutine is cancelled still gets its own cancellation, from `await`, and
 * that changes nothing for the load or the others.
 */
internal class SingleFlight(
    private val scope: CoroutineScope,
    private val loadTimeout: Duration,
    private val timerDispatcher: CoroutineDispatcher,
    private val timeoutError: () -> Throwable,
    private val closedError: () -> Throwable,
    private val sourceCancelledError: (CancellationException) -> Throwable,
    private val afterJoin: (key: String) -> Unit,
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
        load: suspend (SourceDeadline) -> Any?,
    ): Any? {
        val fresh = Flight()
        val running = flights.putIfAbsent(key, fresh)
        if (running != null) afterJoin(key)
        val flight = running ?: fresh.also { start(key, it, load) }
        return when (val outcome = flight.outcome.await()) {
            is Outcome.Value -> outcome.value
            is Outcome.Failure -> throw outcome.error
        }
    }

    /** Detaches the load in flight of [key], if any: later readers start their own. The detached load keeps running. */
    fun forget(key: String) {
        flights.remove(key)
    }

    /** [forget] for every key. */
    fun forgetAll() {
        flights.clear()
    }

    private fun start(
        key: String,
        flight: Flight,
        load: suspend (SourceDeadline) -> Any?,
    ) {
        val job =
            scope.launch {
                val loadJob = currentCoroutineContext().job
                val deadline =
                    SourceDeadline { onTimeout ->
                        // Not on the dispatcher of the loads: if blocked sources fill it, nothing there could run this.
                        scope.launch(timerDispatcher) {
                            delay(loadTimeout)
                            if (!flight.outcome.isCompleted) {
                                onTimeout()
                                if (finish(key, flight, Outcome.Failure(timeoutError()))) loadJob.cancel()
                            }
                        }
                    }
                val outcome =
                    try {
                        Outcome.Value(load(deadline))
                    } catch (failure: Throwable) {
                        Outcome.Failure(
                            when {
                                failure !is CancellationException -> failure

                                // The library cancelled every load: `close()`. Waiters must not take it for theirs.
                                cacheClosed -> closedError()

                                // Otherwise it is the source's own (a `withTimeout` inside it, or a cancel of its
                                // own job): thrown as is, each waiter would take it for its own cancellation. A
                                // load cancelled by the `loadTimeout` timer lands here too, but the timer completed
                                // the flight first, so `finish` keeps the LoadTimeoutException and drops this one.
                                else -> sourceCancelledError(failure)
                            },
                        )
                    }
                finish(key, flight, outcome)
            }
        job.invokeOnCompletion {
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
