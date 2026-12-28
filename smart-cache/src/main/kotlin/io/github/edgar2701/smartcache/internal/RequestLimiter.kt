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

/**
 * Marks the coroutine that probes and recovers, and the one that retries the leftover or undeleted keys (§3.2): its
 * requests take no turn, see [RequestLimiter.send].
 */
internal object RecoveryTraffic : CoroutineContext.Element, CoroutineContext.Key<RecoveryTraffic> {
    override val key: CoroutineContext.Key<*> get() = this
}

/**
 * Bounds the requests that the one GLIDE client of an instance has uncompleted, below the limit set on the client
 * ([GLIDE_LIMIT]): above its limit GLIDE rejects a request without sending it, and a rejected `DEL` would be lost. A
 * request over [maxRequests] waits in line, and is handed to GLIDE in the order of the line.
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
 * **Recovery** ([RecoveryTraffic]) takes no turn and does not wait in line, but its writes do wait behind the
 * uncompleted write of their key. It has at most [OutageLimits.KEYS_IN_FLIGHT] keys in flight, and so does the deletion
 * of the leftover keys, which runs in normal mode, as the retries of the undeleted keys, one at a time, do. What a new
 * outage leaves uncompleted of them stays counted by GLIDE until it completes. [GLIDE_LIMIT] leaves room for all of it.
 *
 * **One uncompleted write per key.** GLIDE does not keep the order of its calls (measured with 2.6.0): a `DEL` handed
 * to it while a `SET` of the key is uncompleted may be applied first, and the value stays. So a write waits until the
 * one before it of the same key is completed. The `SET` of a load ([sendLoaded]) takes its key too, but never waits for
 * it: behind another write of the key it is not sent.
 */
internal class RequestLimiter(
    maxRequests: Int = MAX_REQUESTS,
) {
    /** Guards [free], [line], [writing], [serving] and the change of [closed]. Nothing is sent or completed while it is held. */
    private val lock = Any()
    private var free = maxRequests
    private val line = ArrayDeque<Waiting<*>>()

    /** For each key with an uncompleted write, the writes of it that wait behind that one. */
    private val writing = HashMap<String, ArrayDeque<Waiting<*>>>()

    /** Whether a thread is sending what was in line; only one does at a time, so the line is sent in its order. */
    private var serving = false

    /** While this thread serves the line, what it completes waits here: it must not hold up the sending. */
    private val completions = ThreadLocal<MutableList<() -> Unit>>()

    @Volatile var gate: OutageGate = OutageGate.None

    @Volatile private var closed = false

    /** [send] of a request that writes no key. */
    suspend fun <T> send(request: () -> CompletableFuture<T>): CompletableFuture<T> = send(null, request)

    /**
     * Calls [request] now, or puts it in line, and gives back a future with its outcome. It fails with an unavailable
     * [L2StoreException], without [request] being called, once [close] was called, or when it had to wait and the
     * instance is in outage mode by the time its turn comes ([L2StoreException.refusedByOutage]).
     *
     * [writes] is the key that [request] sets or deletes, or `null`. A write is not called while another one of its key
     * is uncompleted, neither a request of the recovery: it waits behind it, without a turn and without delaying other
     * keys.
     */
    suspend fun <T> send(
        writes: String?,
        request: () -> CompletableFuture<T>,
    ): CompletableFuture<T> = checkNotNull(submit(writes, waitsForKey = true, request))

    /**
     * [send] of the `SET` of a load on the key [writes], which is not sent if another write of the key is uncompleted,
     * or if [isCurrent] is `false` once the key is taken and the turn has come, right before [request] would be called.
     * A request that is not sent for these reasons completes the future with `null`; it is not a failure.
     *
     * [isCurrent] may be called from any thread, the one that completed another request included: it must not block.
     */
    suspend fun <T : Any> sendLoaded(
        writes: String,
        isCurrent: () -> Boolean,
        request: () -> CompletableFuture<T?>,
    ): CompletableFuture<T?> =
        submit(writes, waitsForKey = false) {
            // Over at once when skipped: its turn and its key are passed on as those of any completed request.
            if (isCurrent()) request() else CompletableFuture.completedFuture(null)
        } ?: CompletableFuture.completedFuture(null)

    /** [send]; without [waitsForKey], gives back `null`, and takes nothing, if the key has an uncompleted write. */
    private suspend fun <T> submit(
        writes: String?,
        waitsForKey: Boolean,
        request: () -> CompletableFuture<T>,
    ): CompletableFuture<T>? {
        val turnless = currentCoroutineContext()[RecoveryTraffic] != null
        val waiting = Waiting(writes, turnless, request, CompletableFuture<T>())
        val now =
            synchronized(lock) {
                if (closed) throw closedFailure()
                val behind = writes?.let { writing[it] }
                if (behind != null) {
                    if (!waitsForKey) return null
                    behind.addLast(waiting)
                    false
                } else {
                    if (writes != null) writing[writes] = ArrayDeque()
                    turnless || takeTurn(waiting)
                }
            }
        if (now) {
            var started = false
            try {
                start(waiting)
                started = true
            } finally {
                if (!started) finish(waiting)
            }
        }
        return waiting.outcome.thenApply { it }
    }

    /** Takes a turn for [waiting], or puts it in line. Call it with [lock] held. */
    private fun takeTurn(waiting: Waiting<*>): Boolean {
        val full = free == 0 || line.isNotEmpty() || serving
        if (full) line.addLast(waiting) else free--
        return !full
    }

    /** From now on nothing is sent, and what waits, in line or behind a write, fails at once. */
    fun close() {
        val dropped =
            synchronized(lock) {
                closed = true
                (line + writing.values.flatten()).also {
                    line.clear()
                    writing.clear()
                }
            }
        dropped.forEach { it.outcome.completeExceptionally(closedFailure()) }
    }

    /** Calls the request of [waiting]; its turn and its key are passed on when its future completes. */
    private fun <T> start(waiting: Waiting<T>) {
        waiting.request().whenComplete { value, failure ->
            try {
                // Those of the recovery too: the retries of the undeleted keys run in normal mode. While the instance
                // is down, the gate does nothing.
                if (failure != null) report(failure)
            } finally {
                // The next in line first: whoever waits for this outcome cannot hold the line.
                finish(waiting)
                settle { if (failure == null) waiting.outcome.complete(value) else waiting.outcome.completeExceptionally(failure) }
            }
        }
    }

    /** Passes on the turn and the key of [finished], which is over. */
    private fun finish(finished: Waiting<*>) {
        val recovery =
            synchronized(lock) {
                if (!finished.turnless) free++
                finished.writes?.let(::passOn)
            }
        recovery?.let { serve(it) }
        serveLine()
    }

    /**
     * Lets the next write of [key] go: to the line, or returned if it takes no turn. Call it with [lock] held. Nothing
     * is kept for a key without writes.
     */
    private fun passOn(key: String): Waiting<*>? {
        val behind = writing[key] ?: return null
        val next = behind.removeFirstOrNull()
        if (next == null) writing.remove(key)
        if (next == null || next.turnless) return next
        line.addLast(next)
        return null
    }

    /**
     * Sends what is in line while there are turns, unless another call is already doing it: that one takes it too. A
     * loop, and not one call inside another, for the requests that are over at once (refused, or a future complete on
     * return): a long line of them must not overflow the stack.
     */
    private fun serveLine() {
        synchronized(lock) {
            if (serving || free == 0 || line.isEmpty()) return
            serving = true
        }
        val after = ArrayList<() -> Unit>()
        completions.set(after)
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
            completions.remove()
            if (!done) synchronized(lock) { serving = false }
            after.forEach { it() }
        }
    }

    /** Runs [completion] now, or after the line is served if this thread is serving it. */
    private fun settle(completion: () -> Unit) {
        val after = completions.get()
        if (after == null) completion() else after.add(completion)
    }

    /** Sends [waiting], which waited: the outage mode may have begun meanwhile. */
    private fun <T> serve(waiting: Waiting<T>) {
        var started = false
        try {
            if (!waiting.turnless && gate.isDown) {
                throw L2StoreException("OutageMode", unavailable = true, refusedByOutage = true)
            }
            start(waiting)
            started = true
        } catch (failure: Throwable) {
            settle { waiting.outcome.completeExceptionally(failure) }
        } finally {
            if (!started) finish(waiting)
        }
    }

    private fun closedFailure() = L2StoreException("ClosingException", unavailable = true)

    private fun report(failure: Throwable) {
        val cause = unwrap(failure)
        // While closing, a failure says nothing about Valkey.
        if (!closed && saysNoAnswer(cause)) gate.noAnswer(cause.javaClass.simpleName)
    }

    private class Waiting<T>(
        val writes: String?,
        /** A request of the recovery ([RecoveryTraffic]). */
        val turnless: Boolean,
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
