// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.models.exceptions.CircuitBreakerException
import glide.api.models.exceptions.ClosingException
import glide.api.models.exceptions.ConnectionException
import glide.api.models.exceptions.RequestException
import glide.api.models.exceptions.TimeoutException
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException

/*
 * How GLIDE 2.6.0 fails, measured against Valkey 9.2.1 (PLAN §2 and §3.2):
 * - standalone, server down: TimeoutException, at runtime and at the first command of a lazy client; but a lazy client
 *   whose connection fails gives a RequestException when GLIDE gives up before `requestTimeout`, so `PING` and
 *   `SUBSCRIBE` also use the TCP check ([GlideConnection.noAnswerWithoutSeed]);
 * - a refused password, NOAUTH, a missing ACL permission, WRONGTYPE: RequestException;
 * - cluster, every node down (and right after one stops): RequestException ("connection in recovery"), the same type as
 *   a refused order. A TCP check of the seeds ([SeedCheck]) and, when none answers, a `PING` through the client tell
 *   them apart ([ClusterCheck]); the message is never read.
 * Only GlideL2Store, GlideInvalidationBus and this file name GLIDE classes: `local` mode never loads them (PLAN §5.1).
 */

/**
 * Translates a GLIDE failure into an [L2StoreException] by the type of the error, never by its message. Connection
 * errors and timeouts are [L2StoreException.unavailable]. A `RequestException` is a refused order (data or
 * permissions), except in two cases: GLIDE threw it without sending the order ([rejectedBeforeSending]), or, in
 * [cluster], the cluster does not answer ([clusterAnswers]). Both are unavailable.
 */
internal suspend fun classifyGlideError(
    error: Throwable,
    cluster: Boolean,
    clusterAnswers: suspend () -> Boolean,
): L2StoreException {
    val cause = unwrap(error)
    // Already classified: a request that was never sent ([RequestLimiter]).
    if (cause is L2StoreException) return cause
    val reason = cause.javaClass.simpleName
    val unavailable =
        when {
            saysNoAnswer(cause) -> true
            cause is RequestException -> rejectedBeforeSending(cause) || (cluster && !clusterAnswers())
            else -> false
        }
    return L2StoreException(reason, unavailable)
}

/** Whether the type of [cause], already unwrapped, is that of a request that got no answer. */
internal fun saysNoAnswer(cause: Throwable): Boolean =
    cause is TimeoutException || cause is ConnectionException || cause is ClosingException || cause is CircuitBreakerException

/**
 * Whether GLIDE 2.6.0 threw [error] by itself, without sending the order: its limit of requests in flight, checked in
 * Java or in the native call that submits. It has the type of a refusal of Valkey, so where it was thrown tells them
 * apart. [RequestLimiter] keeps the instance below the limit; this is for the case that it did not.
 */
private fun rejectedBeforeSending(error: RequestException): Boolean =
    error.stackTrace.any { frame ->
        (frame.className == "glide.internal.AsyncRegistry" && frame.methodName == "enforceInflightLimit") ||
            (frame.className == "glide.internal.GlideNativeBridge" && frame.methodName == "executeCommandAsync")
    }

internal fun unwrap(error: Throwable): Throwable {
    var current = error
    while ((current is ExecutionException || current is CompletionException) && current.cause != null) current = current.cause!!
    return current
}

/**
 * Awaits a GLIDE [future] and classifies its failure ([classifyGlideError]). A [CancellationException] is rethrown only
 * when the caller's coroutine is cancelled; a future cancelled by someone else becomes an unavailable
 * [L2StoreException], so that the caller does not stop as if it had been cancelled.
 */
internal suspend fun <T> awaitGlide(
    future: CompletableFuture<T>,
    cluster: Boolean,
    clusterAnswers: suspend () -> Boolean,
): T =
    try {
        future.await()
    } catch (cancelled: CancellationException) {
        currentCoroutineContext().ensureActive()
        throw L2StoreException(cancelled.javaClass.simpleName, unavailable = true)
    } catch (failure: Exception) {
        throw classifyGlideError(failure, cluster, clusterAnswers)
    }

/** At most one [check] in flight: callers that ask at the same time wait for it; a later call checks again. */
private class SharedCheck(
    dispatcher: CoroutineDispatcher,
) {
    // Not the scope of a caller: a caller that is cancelled must not cancel the check that others wait for.
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val inFlight = AtomicReference<Deferred<Boolean>?>()

    /** Waits for the check in flight; without one, starts [check]. */
    suspend fun await(check: suspend () -> Boolean): Boolean {
        while (true) {
            inFlight.get()?.let { return it.await() }
            val started = scope.async(start = CoroutineStart.LAZY) { check() }
            if (inFlight.compareAndSet(null, started)) {
                started.invokeOnCompletion { inFlight.compareAndSet(started, null) }
                started.start()
                return started.await()
            }
            started.cancel()
        }
    }
}

/** An auxiliary key in the slot of [key]. */
internal fun sameSlotKey(key: String): String? = key

/**
 * Whether a cluster answers: a seed by TCP or, when none does, a [probe] through the client, which knows the discovered
 * nodes, so that a stopped configured node does not look like a stopped cluster. The [probe] receives the key of the
 * order that failed, null for an order without a key; today it is a `PING` whatever the key. A [probe] that fails, or
 * that does not end within [timeoutMillis], is no answer. Callers that ask at the same time share one check, with the
 * key of whoever started it; a later call checks again. Measured with GLIDE 2.6.0 and three primaries: with one node stopped, the configured one or another, `ping()`
 * answers in milliseconds, also under `CLUSTERDOWN`; with all stopped it fails at once with RequestException.
 */
internal class ClusterCheck(
    private val seedsAnswer: suspend () -> Boolean,
    private val probe: suspend (key: String?) -> Unit,
    private val timeoutMillis: Long,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val shared = SharedCheck(dispatcher)

    /** Whether the cluster answers, asked for the order on [key] that failed. */
    suspend fun answers(key: String?): Boolean = shared.await { seedsAnswer() || probeAnswers(key) }

    private suspend fun probeAnswers(key: String?): Boolean =
        try {
            withTimeoutOrNull(timeoutMillis) { probe(key) } != null
        } catch (_: Exception) {
            // A CancellationException too: the check runs in its own scope, so it can only be that of GLIDE's future.
            false
        }
}

/**
 * The TCP check of the seeds (of a cluster, or the one server of standalone): whether any address of the configured host answers on its port. Callers
 * that ask at the same time wait for the same check (one check in flight, never a storm of connections); a later call
 * checks again. A host that does not resolve counts as down.
 */
internal class SeedCheck(
    private val addresses: () -> List<InetSocketAddress>,
    private val answers: (InetSocketAddress) -> Boolean,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val shared = SharedCheck(dispatcher)

    suspend fun anyAnswers(): Boolean = shared.await { check() }

    private fun check(): Boolean {
        val targets =
            try {
                addresses()
            } catch (_: UnknownHostException) {
                return false
            }
        return targets.any(answers)
    }

    companion object {
        /** The seeds of [config]: every address its host resolves to, on its port, each tried for `requestTimeout`. */
        fun of(config: ValkeyConfig): SeedCheck =
            SeedCheck(
                addresses = { InetAddress.getAllByName(config.host).map { InetSocketAddress(it, config.port) } },
                answers = { address ->
                    try {
                        Socket().use { it.connect(address, config.requestTimeoutMillis) }
                        true
                    } catch (_: IOException) {
                        false
                    }
                },
            )
    }
}
