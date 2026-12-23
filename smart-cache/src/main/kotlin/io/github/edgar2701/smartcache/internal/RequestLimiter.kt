// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlinx.coroutines.currentCoroutineContext
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.CoroutineContext

/** What a [RequestLimiter] needs from the outage mode of the instance (§3.2). */
internal interface OutageGate {
    /** Whether the instance is in outage mode. */
    val isDown: Boolean

    /** A request got no answer, with a failure of class [reason]. Never blocks and never calls Valkey. */
    fun noAnswer(reason: String)

    /** Before the instance has an outage mode: the client is connecting. */
    object None : OutageGate {
        override val isDown: Boolean get() = false

        override fun noAnswer(reason: String) = Unit
    }
}

/** Marks the coroutine that probes and recovers (§3.2): its requests take no turn, see [RequestLimiter.send]. */
internal object RecoveryTraffic : CoroutineContext.Element, CoroutineContext.Key<RecoveryTraffic> {
    override val key: CoroutineContext.Key<*> get() = this
}

/**
 * Bounds the requests that the one GLIDE client of an instance has uncompleted, below the limit set on the client
 * ([GLIDE_LIMIT]): above its limit GLIDE rejects a request without sending it, and a rejected `DEL` would be lost. A
 * request over [maxRequests] waits in line, in order of arrival.
 *
 * **Requests wait, not coroutines.** The line holds the requests themselves, and whoever completes one sends the next
 * from the thread that completed it, GLIDE's. So a turn never goes to a coroutine that cannot run (a source that blocks
 * its dispatcher), and cancelling a caller takes nothing out of the line: what was ordered is sent.
 *
 * **A turn lasts as long as GLIDE counts the request**: until the future that GLIDE returned completes, by an answer or
 * by `requestTimeout`. GLIDE goes on counting a request that nobody waits for (measured with 2.6.0), so [send] gives
 * back a copy of the future, and cancelling the copy cancels nothing.
 *
 * **A hung Valkey.** A request with no answer tells the [gate] before it gives its turn back, so those in line find the
 * instance in outage mode and fail at once, without being sent, instead of each waiting for its own timeout.
 *
 * **Recovery** ([RecoveryTraffic]) is one coroutine per instance, with one request at a time: it takes no turn, so it
 * never waits behind the others. [GLIDE_LIMIT] leaves room for it.
 */
internal class RequestLimiter(
    maxRequests: Int = MAX_REQUESTS,
) {
    /** Guards [free], [line], [serving] and the change of [closed]. Nothing is sent or completed while it is held. */
    private val lock = Any()
    private var free = maxRequests
    private val line = ArrayDeque<Waiting<*>>()

    /** Whether a thread is sending what was in line; only one does at a time, so the line is sent in its order. */
    private var serving = false

    @Volatile var gate: OutageGate = OutageGate.None

    @Volatile private var closed = false

    /**
     * Calls [request] now, or puts it in line, and gives back a future with its outcome. It fails with an unavailable
     * [L2StoreException], without [request] being called, once [close] was called, or when it had to wait and the
     * instance is in outage mode by the time its turn comes ([L2StoreException.refusedByOutage]).
     */
    suspend fun <T> send(request: () -> CompletableFuture<T>): CompletableFuture<T> {
        if (currentCoroutineContext()[RecoveryTraffic] != null) {
            if (closed) throw closedFailure()
            return request().thenApply { it }
        }
        val outcome = CompletableFuture<T>()
        val waits =
            synchronized(lock) {
                if (closed) throw closedFailure()
                val full = free == 0 || line.isNotEmpty() || serving
                if (full) line.addLast(Waiting(request, outcome)) else free--
                full
            }
        if (!waits) {
            var started = false
            try {
                start(request, outcome)
                started = true
            } finally {
                if (!started) release()
            }
        }
        return outcome.thenApply { it }
    }

    /** From now on nothing is sent, and what waits in line fails at once. */
    fun close() {
        val dropped =
            synchronized(lock) {
                closed = true
                line.toList().also { line.clear() }
            }
        dropped.forEach { it.outcome.completeExceptionally(closedFailure()) }
    }

    /** Calls [request], which holds a turn: the turn comes back when its future completes. */
    private fun <T> start(
        request: () -> CompletableFuture<T>,
        outcome: CompletableFuture<T>,
    ) {
        request().whenComplete { value, failure ->
            try {
                if (failure != null) report(failure)
            } finally {
                // The next in line first: whoever waits for this outcome cannot hold the line.
                release()
                if (failure == null) outcome.complete(value) else outcome.completeExceptionally(failure)
            }
        }
    }

    /**
     * Gives a turn back and serves the line, unless another call is already doing it: that one takes the turn too. A
     * loop, and not one call inside another, for the requests that are over at once (refused, or a future complete on
     * return): a long line of them must not overflow the stack.
     */
    private fun release() {
        synchronized(lock) {
            free++
            if (serving) return
            serving = true
        }
        var done = false
        try {
            while (true) {
                val next =
                    synchronized(lock) {
                        val waiting = if (free > 0) line.removeFirstOrNull() else null
                        if (waiting == null) {
                            serving = false
                            done = true
                        } else {
                            free--
                        }
                        waiting
                    } ?: return
                serve(next)
            }
        } finally {
            if (!done) synchronized(lock) { serving = false }
        }
    }

    private fun <T> serve(waiting: Waiting<T>) {
        var started = false
        try {
            if (gate.isDown) throw L2StoreException("OutageMode", unavailable = true, refusedByOutage = true)
            start(waiting.request, waiting.outcome)
            started = true
        } catch (failure: Throwable) {
            waiting.outcome.completeExceptionally(failure)
        } finally {
            if (!started) release()
        }
    }

    private fun closedFailure() = L2StoreException("ClosingException", unavailable = true)

    private fun report(failure: Throwable) {
        val cause = unwrap(failure)
        // While closing, a failure says nothing about Valkey.
        if (!closed && saysNoAnswer(cause)) gate.noAnswer(cause.javaClass.simpleName)
    }

    private class Waiting<T>(
        val request: () -> CompletableFuture<T>,
        val outcome: CompletableFuture<T>,
    )

    companion object {
        /** The requests of the operations that an instance has uncompleted at most. */
        const val MAX_REQUESTS = 500

        /**
         * GLIDE's own limit, set on the client. Twice [MAX_REQUESTS], because GLIDE's Java timer can complete a request a
         * moment before its native core frees it, and a margin for the requests of the recovery.
         */
        const val GLIDE_LIMIT = 2 * MAX_REQUESTS + 100
    }
}
