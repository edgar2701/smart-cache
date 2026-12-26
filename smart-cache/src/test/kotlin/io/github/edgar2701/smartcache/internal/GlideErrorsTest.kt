// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.models.exceptions.CircuitBreakerException
import glide.api.models.exceptions.ClosingException
import glide.api.models.exceptions.ConnectionException
import glide.api.models.exceptions.ExecAbortException
import glide.api.models.exceptions.RequestException
import glide.api.models.exceptions.TimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * A connection error or a timeout enters outage mode, a data or permission error does not, by the type of
 * GLIDE's exception and never by its message. In cluster a `RequestException` is also what a cluster that is down
 * gives (measured), so there the TCP check of the seeds decides.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GlideErrorsTest {
    private val noSeedCheck: suspend () -> Boolean = { throw AssertionError("the seeds must not be checked") }

    @Test
    fun `timeouts and connection errors are unavailable, standalone or cluster`() =
        runTest {
            for (error in listOf(TimeoutException("t"), ConnectionException("c"), ClosingException("x"), CircuitBreakerException("b"))) {
                for (cluster in listOf(false, true)) {
                    val classified = classifyGlideError(error, cluster, noSeedCheck)
                    assertTrue(classified.unavailable, "$error, cluster=$cluster")
                    assertEquals(error.javaClass.simpleName, classified.reason)
                }
            }
        }

    @Test
    fun `a RequestException in standalone is a refused order, without checking the seeds`() =
        runTest {
            val classified = classifyGlideError(RequestException("WRONGTYPE key=app:users:1"), cluster = false, noSeedCheck)

            assertFalse(classified.unavailable)
            assertEquals("RequestException", classified.reason)
            assertFalse(classified.message!!.contains("app:users"))
        }

    @Test
    fun `a RequestException in cluster is unavailable only if no seed answers`() =
        runTest {
            assertTrue(classifyGlideError(RequestException("x"), cluster = true) { false }.unavailable)
            assertFalse(classifyGlideError(RequestException("x"), cluster = true) { true }.unavailable)
        }

    /** The error GLIDE throws by itself, at the limit of requests in flight: it never reached Valkey. */
    private fun thrownBy(
        className: String,
        method: String,
    ) = RequestException("x").apply { stackTrace = arrayOf(StackTraceElement(className, method, null, -1)) }

    @Test
    fun `a RequestException of GLIDE's own limit of requests is not a refused order`() =
        runTest {
            val origins =
                listOf(
                    thrownBy("glide.internal.AsyncRegistry", "enforceInflightLimit"),
                    thrownBy("glide.internal.GlideNativeBridge", "executeCommandAsync"),
                )
            for (error in origins) {
                for (cluster in listOf(false, true)) {
                    assertTrue(classifyGlideError(error, cluster, noSeedCheck).unavailable, "${error.stackTrace[0]}, cluster=$cluster")
                }
            }
            val answered = thrownBy("glide.internal.AsyncRegistry", "completeCallbackWithErrorCode")
            assertFalse(classifyGlideError(answered, cluster = false, noSeedCheck).unavailable)
        }

    @Test
    fun `wrapped errors are unwrapped, and anything else is a refused order that keeps only its class name`() =
        runTest {
            assertTrue(classifyGlideError(ExecutionException(TimeoutException("t")), cluster = false, noSeedCheck).unavailable)
            assertFalse(classifyGlideError(ExecAbortException("e"), cluster = false, noSeedCheck).unavailable)
            val other = classifyGlideError(IllegalStateException("password=hunter2"), cluster = false, noSeedCheck)
            assertFalse(other.unavailable)
            assertEquals("IllegalStateException", other.reason)
            assertFalse(other.message!!.contains("hunter2"))
            assertEquals(null, other.cause)
        }

    @Test
    fun `a future cancelled by someone else becomes an L2StoreException, not a cancellation of the caller`() =
        runTest {
            val future = CompletableFuture<String>()
            future.cancel(true)

            val thrown = runCatching { awaitGlide(future, cluster = false, noSeedCheck) }.exceptionOrNull()

            assertTrue(thrown is L2StoreException, "got $thrown")
            assertTrue((thrown as L2StoreException).unavailable)
        }

    @Test
    fun `a caller that is cancelled gets its own cancellation`() =
        runTest {
            val future = CompletableFuture<String>()
            var thrown: Throwable? = null
            val job = launch { thrown = runCatching { awaitGlide(future, cluster = false, noSeedCheck) }.exceptionOrNull() }
            runCurrent()
            job.cancel()
            job.join()

            assertTrue(thrown is CancellationException && thrown !is L2StoreException, "got $thrown")
        }

    @Test
    fun `a GLIDE failure of the future is classified`() =
        runTest {
            val future = CompletableFuture<String>()
            future.completeExceptionally(RequestException("NOPERM"))

            val thrown = runCatching { awaitGlide(future, cluster = true) { false } }.exceptionOrNull()

            assertTrue(thrown is L2StoreException && thrown.unavailable, "got $thrown")
        }

    @Test
    fun `simultaneous checks of the seeds share one probe`() =
        runTest {
            val connects = AtomicInteger()
            val check =
                SeedCheck(
                    addresses = { listOf(InetSocketAddress.createUnresolved("a", 1), InetSocketAddress.createUnresolved("b", 1)) },
                    answers = {
                        connects.incrementAndGet()
                        false
                    },
                    dispatcher = StandardTestDispatcher(testScheduler),
                )

            val results = List(5) { async(start = CoroutineStart.UNDISPATCHED) { check.anyAnswers() } }.awaitAll()

            assertEquals(List(5) { false }, results)
            assertEquals(2, connects.get(), "one probe of the two addresses for the five callers")
            check.anyAnswers()
            assertEquals(4, connects.get(), "a later failure probes again")
        }

    @Test
    fun `the cluster counts as up when any seed answers, and the check stops there`() =
        runTest {
            val tried = mutableListOf<String>()
            val check =
                SeedCheck(
                    addresses = { listOf("a", "b", "c").map { InetSocketAddress.createUnresolved(it, 1) } },
                    answers = {
                        tried += it.hostString
                        it.hostString == "b"
                    },
                    dispatcher = StandardTestDispatcher(testScheduler),
                )

            assertTrue(check.anyAnswers())
            assertEquals(listOf("a", "b"), tried)
        }

    @Test
    fun `a host that does not resolve counts as down`() =
        runTest {
            val check =
                SeedCheck(
                    addresses = { throw UnknownHostException("valkey.internal") },
                    answers = { true },
                    dispatcher = StandardTestDispatcher(testScheduler),
                )

            assertFalse(check.anyAnswers())
        }

    /** A [ClusterCheck] over doubles, on the test's scheduler, that counts its checks of the seeds and its `PING`s. */
    private class Checked(
        scope: TestScope,
        seedAnswers: Boolean = false,
        ping: suspend () -> Unit = {},
    ) {
        var seedChecks = 0
        var pings = 0
        val check =
            ClusterCheck(
                seedsAnswer = {
                    seedChecks++
                    seedAnswers
                },
                ping = {
                    pings++
                    ping()
                },
                timeoutMillis = PING_TIMEOUT,
                dispatcher = StandardTestDispatcher(scope.testScheduler),
            )
    }

    @Test
    fun `a cluster with a seed that answers is up, and no PING is sent`() =
        runTest {
            val cluster = Checked(this, seedAnswers = true)

            assertTrue(cluster.check.answers())
            assertEquals(1, cluster.seedChecks)
            assertEquals(0, cluster.pings)
        }

    @Test
    fun `with no seed answering, a PING that answers means the cluster is up`() =
        runTest {
            val cluster = Checked(this)

            assertTrue(cluster.check.answers(), "the PING answered")
            assertEquals(1, cluster.pings)
        }

    @Test
    fun `with no seed answering, a PING that fails means the cluster is down, whatever it throws`() =
        runTest {
            val cancelledByGlide = CompletableFuture<String>().apply { cancel(true) }
            val failures: List<Pair<String, suspend () -> Unit>> =
                listOf(
                    "RequestException" to { throw RequestException("connection in recovery") },
                    "ClosingException" to { throw ClosingException("closed") },
                    "a failed future" to {
                        CompletableFuture<String>().apply { completeExceptionally(TimeoutException("t")) }.await()
                    },
                    "no client" to { throw IllegalStateException("no client") },
                    "CancellationException" to { throw CancellationException("cancelled") },
                    "a future that GLIDE cancelled" to { cancelledByGlide.await() },
                )
            for ((name, failure) in failures) {
                val cluster = Checked(this, ping = failure)

                val answer = runCatching { cluster.check.answers() }

                assertEquals(Result.success(false), answer, name)
                assertEquals(1, cluster.pings, "$name: the PING was sent")
                assertFalse(cluster.check.answers(), "$name, again")
                assertEquals(2, cluster.pings, "$name: a later call sends another PING")
            }
        }

    @Test
    fun `with no seed answering, a PING that does not end means the cluster is down after the timeout`() =
        runTest {
            val cluster = Checked(this, ping = { awaitCancellation() })

            assertFalse(cluster.check.answers())
            assertEquals(PING_TIMEOUT, currentTime)
            assertEquals(1, cluster.pings)

            assertFalse(cluster.check.answers(), "a later call checks again")
            assertEquals(2 * PING_TIMEOUT, currentTime)
            assertEquals(2, cluster.pings)
        }

    @Test
    fun `callers that ask at the same time share one check of the seeds and one PING`() =
        runTest {
            val reply = CompletableDeferred<Unit>()
            val cluster = Checked(this, ping = { reply.await() })

            val callers = List(5) { async { cluster.check.answers() } }
            runCurrent()
            assertEquals(1, cluster.seedChecks, "one check of the seeds for the five callers")
            assertEquals(1, cluster.pings, "one PING for the five callers")
            reply.complete(Unit)

            assertEquals(List(5) { true }, callers.awaitAll())
            assertTrue(cluster.check.answers())
            assertEquals(2, cluster.seedChecks, "a later call checks the seeds again")
            assertEquals(2, cluster.pings, "a later call sends another PING")
        }

    @Test
    fun `a caller that is cancelled gets its cancellation and the others still get the answer of the check`() =
        runTest {
            val reply = CompletableDeferred<Unit>()
            val cluster = Checked(this, ping = { reply.await() })
            var thrown: Throwable? = null
            // The first one, which started the check.
            val cancelled = launch { thrown = runCatching { cluster.check.answers() }.exceptionOrNull() }
            val other = async { cluster.check.answers() }
            runCurrent()
            assertEquals(1, cluster.pings, "both wait for one PING")

            cancelled.cancel()
            runCurrent()

            assertTrue(cancelled.isCompleted, "the cancelled caller does not wait for the PING")
            assertTrue(thrown is CancellationException, "got $thrown")
            assertTrue(other.isActive, "the other caller still waits")
            reply.complete(Unit)
            assertTrue(other.await(), "the check went on")
            assertEquals(1, cluster.pings)
            assertEquals(0L, currentTime, "nothing waited for the timeout")
        }

    @Test
    fun `in cluster a RequestException with no seed answering is a refused order when the PING answers`() =
        runTest {
            val cluster = Checked(this)

            val classified = classifyGlideError(RequestException("x"), cluster = true, cluster.check::answers)

            assertFalse(classified.unavailable)
            assertEquals("RequestException", classified.reason)
            assertEquals(1, cluster.pings)
        }

    @Test
    fun `in cluster a RequestException is unavailable when the PING fails or does not end`() =
        runTest {
            val failing = Checked(this, ping = { throw RequestException("connection in recovery") })
            val silent = Checked(this, ping = { awaitCancellation() })

            assertTrue(classifyGlideError(RequestException("x"), cluster = true, failing.check::answers).unavailable)
            assertEquals(1, failing.pings)
            assertEquals(0L, currentTime)
            assertTrue(classifyGlideError(RequestException("x"), cluster = true, silent.check::answers).unavailable)
            assertEquals(1, silent.pings)
            assertEquals(PING_TIMEOUT, currentTime)
        }

    @Test
    fun `orders that are refused together send a single PING`() =
        runTest {
            val reply = CompletableDeferred<Unit>()
            val cluster = Checked(this, ping = { reply.await() })

            val orders = List(5) { async { classifyGlideError(RequestException("x"), cluster = true, cluster.check::answers) } }
            runCurrent()
            assertEquals(1, cluster.pings)
            reply.complete(Unit)

            assertEquals(List(5) { false }, orders.awaitAll().map { it.unavailable })
            assertEquals(1, cluster.pings)
        }

    private companion object {
        const val PING_TIMEOUT = 1_000L
    }
}
