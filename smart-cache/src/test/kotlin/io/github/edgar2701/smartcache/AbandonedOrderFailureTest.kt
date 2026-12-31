// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.DefaultSmartCachesAsync
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CompletableFuture

/**
 * A failure of `invalidate` or `put` that the cancelled future of Java can no longer carry is logged once (PLAN §3.2),
 * also when it is an `Error` of an order that was over at once, and when the cancellation arrives as the failure is being
 * handed over.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AbandonedOrderFailureTest {
    private val store = InMemoryL2Store()
    private val logger = CapturingLogger()

    /** The future that the order under test gave, for the checkpoint that cancels it. */
    private var future: CompletableFuture<Void?>? = null
    private var cancelOnHandover = false

    private fun TestScope.withCache(block: (SmartCacheAsync<String, String>) -> Unit) {
        val checkpoints = Checkpoints(afterOrder = { if (cancelOnHandover) assertTrue(future!!.cancel(true)) })
        val caches = remoteCaches(store, checkpoints = checkpoints, logger = logger)
        DefaultSmartCachesAsync(caches, StandardTestDispatcher(testScheduler)).use { facade ->
            val source = { _: String -> CompletableFuture.completedFuture("source") }
            block(facade.cache("c", String::class.java, String::class.java, source, CacheOptions.ttl(Duration.ofMinutes(10))))
        }
    }

    /** The line of the undeleted key (task 10.4.1) and nothing else: none of an abandoned order. */
    private fun assertOnlyUndeleted(name: String) {
        assertEquals(1, logger.messages.size, logger.text())
        val warning = logger.messages.single()
        assertTrue(warning.startsWith("WARNING Valkey refused to delete or replace 1 changed keys ($name)"), warning)
        assertFalse("had stopped waiting" in warning, warning)
        assertFalse(KEY in logger.text() || VALUE in logger.text(), logger.text())
    }

    /** A refusal, or an `Error`, also leaves the key undeleted, which has its own line (tasks 10.4.1 and 12.3). */
    private fun assertAbandonedAndRetried(name: String) {
        assertEquals(2, logger.messages.size, logger.text())
        val abandoned = logger.messages.single { "had stopped waiting" in it }
        assertTrue(abandoned.startsWith("WARNING ") && name in abandoned, abandoned)
        assertTrue(logger.messages.all { it.startsWith("WARNING ") && name in it }, logger.text())
        assertFalse(KEY in logger.text() || VALUE in logger.text(), logger.text())
    }

    private fun TestScope.cancelledAtOnce(
        op: L2Op,
        order: (SmartCacheAsync<String, String>) -> CompletableFuture<Void?>,
    ) {
        store.failAll(op, AssertionError("$KEY $VALUE"))
        withCache { cache ->
            assertTrue(order(cache).cancel(true))
            runCurrent()

            assertAbandonedAndRetried("AssertionError")
        }
    }

    private fun TestScope.cancelledAtHandover(
        op: L2Op,
        failure: Throwable,
        order: (SmartCacheAsync<String, String>) -> CompletableFuture<Void?>,
    ) {
        store.failAll(op, failure)
        cancelOnHandover = true
        withCache { cache ->
            val cancelled = order(cache)
            future = cancelled
            runCurrent()

            assertTrue(cancelled.isCancelled, "cancelled while the failure was handed over")
            assertAbandonedAndRetried("RequestException")
        }
    }

    @Test
    fun `an Error of an invalidate cancelled before it starts is logged`() = runTest { cancelledAtOnce(L2Op.DELETE) { it.invalidate(KEY) } }

    @Test
    fun `an Error of a put cancelled before it starts is logged`() = runTest { cancelledAtOnce(L2Op.SET) { it.put(KEY, VALUE) } }

    @Test
    fun `a refused invalidate cancelled as its failure is handed over is logged`() =
        runTest { cancelledAtHandover(L2Op.DELETE, InMemoryL2Store.rejected()) { it.invalidate(KEY) } }

    @Test
    fun `a refused put cancelled as its failure is handed over is logged`() =
        runTest { cancelledAtHandover(L2Op.SET, InMemoryL2Store.rejected()) { it.put(KEY, VALUE) } }

    @Test
    fun `a waited future gets the Error and only the line of the undeleted key is logged`() =
        runTest {
            store.failAll(L2Op.DELETE, AssertionError("$KEY $VALUE"))
            withCache { cache ->
                val waited = cache.invalidate(KEY)
                runCurrent()

                assertTrue(waited.isCompletedExceptionally)
                assertOnlyUndeleted("AssertionError")
            }
        }

    @Test
    fun `an order that succeeds logs nothing when its future is cancelled as the result is handed over`() =
        runTest {
            cancelOnHandover = true
            withCache { cache ->
                val cancelled = cache.invalidate(KEY)
                future = cancelled
                runCurrent()

                assertTrue(cancelled.isCancelled)
                assertEquals(emptyList<String>(), logger.messages)
            }
        }

    private companion object {
        const val KEY = "key-4711"
        const val VALUE = "value-4711"
    }
}
