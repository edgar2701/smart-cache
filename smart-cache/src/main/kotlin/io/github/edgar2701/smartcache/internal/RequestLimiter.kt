// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Semaphore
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
 * request over [maxRequests] waits for its turn, in order of arrival.
 *
 * **A turn lasts as long as GLIDE counts the request**: until the future that GLIDE returned completes, by an answer or
 * by `requestTimeout`. Cancelling the caller does not end it, because GLIDE goes on counting a request that nobody
 * waits for (measured with 2.6.0): [send] gives back a copy of the future, and cancelling the copy cancels nothing.
 *
 * **A hung Valkey.** A read or write with no answer tells the [gate] before it gives its turn back, so the next in line
 * finds the instance in outage mode and fails at once, without being sent, instead of waiting for its own timeout.
 *
 * **Recovery** ([RecoveryTraffic]) is one coroutine per instance, with one request at a time: it takes no turn, so it
 * never waits behind the others. [GLIDE_LIMIT] leaves room for it.
 */
internal class RequestLimiter(
    maxRequests: Int = MAX_REQUESTS,
) {
    private val turns = Semaphore(maxRequests)

    @Volatile var gate: OutageGate = OutageGate.None

    @Volatile private var closed = false

    /**
     * Calls [request] in its turn. Throws an unavailable [L2StoreException], without calling it, once [close] was called,
     * or when it had to wait and the instance entered outage mode meanwhile. [startsOutage] is `false` for what §3.2
     * does not count as a read or a write (the notices): no answer to them does not put the instance in outage mode.
     */
    suspend fun <T> send(
        request: () -> CompletableFuture<T>,
        startsOutage: Boolean = true,
    ): CompletableFuture<T> {
        if (currentCoroutineContext()[RecoveryTraffic] != null) {
            checkOpen()
            return request().thenApply { it }
        }
        val waited = !turns.tryAcquire()
        if (waited) turns.acquire()
        var sent = false
        try {
            checkOpen()
            if (waited && gate.isDown) throw L2StoreException("OutageMode", unavailable = true)
            val reply =
                request().whenComplete { _, failure ->
                    try {
                        if (failure != null && startsOutage) report(failure)
                    } finally {
                        turns.release()
                    }
                }
            sent = true
            // A copy of it: cancelling `reply` itself would skip its action, and the turn would never come back.
            return reply.thenApply { it }
        } finally {
            if (!sent) turns.release()
        }
    }

    /** From now on nothing is sent: those that wait end as soon as they get their turn. */
    fun close() {
        closed = true
    }

    private fun checkOpen() {
        if (closed) throw L2StoreException("ClosingException", unavailable = true)
    }

    private fun report(failure: Throwable) {
        val cause = unwrap(failure)
        // While closing, a failure says nothing about Valkey.
        if (!closed && saysNoAnswer(cause)) gate.noAnswer(cause.javaClass.simpleName)
    }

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
