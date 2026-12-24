// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.DefaultSmartCachesAsync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.function.Supplier

/** A `DEL` of `write` that Valkey refuses when nobody waits for it any more is logged (PLAN §3.2). */
@OptIn(ExperimentalCoroutinesApi::class)
class AbandonedWriteRefusedTest {
    private val store = InMemoryL2Store().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }
    private val logger = CapturingLogger()

    private fun TestScope.withCache(block: (SmartCaches, SmartCacheAsync<String, String>) -> Unit) {
        val caches = remoteCaches(store, logger = logger)
        DefaultSmartCachesAsync(caches, StandardTestDispatcher(testScheduler)).use { facade ->
            val source = { _: String -> CompletableFuture.completedFuture("source") }
            block(caches, facade.cache("c", String::class.java, String::class.java, source, CacheOptions.ttl(TTL)))
        }
    }

    private fun assertWarnings(count: Int) {
        assertEquals(count, logger.messages.size, logger.text())
        logger.messages.forEach {
            assertTrue(it.startsWith("WARNING ") && "RequestException" in it, it)
        }
        assertFalse(KEY in logger.text() || OTHER_KEY in logger.text(), logger.text())
    }

    private fun TestScope.cancelledFuture(
        warnings: Int,
        write: (SmartCacheAsync<String, String>, Supplier<CompletableFuture<String>>) -> CompletableFuture<String>,
    ) = withCache { _, cache ->
        val stage = CompletableFuture<String>()
        val future = write(cache) { stage }
        runCurrent()
        assertTrue(future.cancel(true))
        runCurrent()
        assertWarnings(0)

        stage.complete("saved")
        runCurrent()

        assertWarnings(warnings)
    }

    @Test
    fun `a cancelled future of write logs the refused DEL`() = runTest { cancelledFuture(1) { cache, block -> cache.write(KEY, block) } }

    @Test
    fun `a cancelled future of writeAll logs each refused DEL`() =
        runTest { cancelledFuture(2) { cache, block -> cache.writeAll(listOf(KEY, OTHER_KEY), block) } }

    @Test
    fun `a waited future of write or writeAll gets the failure and nothing is logged`() =
        runTest {
            withCache { _, cache ->
                val block = Supplier { CompletableFuture.completedFuture("saved") }
                val one = cache.write(KEY, block)
                val two = cache.writeAll(listOf(KEY, OTHER_KEY), block)
                runCurrent()

                assertTrue(one.isCompletedExceptionally && two.isCompletedExceptionally)
                assertWarnings(0)
            }
        }

    private fun TestScope.kotlinCache(caches: SmartCaches) = caches.cache<String, String>("k", source = { "source" }) { ttl = TTL_KOTLIN }

    @Test
    fun `a coroutine cancelled while its block runs logs each refused DEL`() =
        runTest {
            remoteCaches(store, logger = logger).use { caches ->
                val cache = kotlinCache(caches)
                val caller = launch { cache.write(KEY, OTHER_KEY) { awaitCancellation() } }
                runCurrent()

                caller.cancelAndJoin()

                assertWarnings(2)
            }
        }

    @Test
    fun `a coroutine cancelled while a block that goes on runs logs the refused DEL`() =
        runTest {
            remoteCaches(store, logger = logger).use { caches ->
                val cache = kotlinCache(caches)
                val committed = CompletableDeferred<Unit>()
                // runCatching: a block that ignores the cancellation ends in the failure, not in a CancellationException.
                val caller = launch { runCatching { cache.write(KEY) { withContext(NonCancellable) { committed.await() } } } }
                runCurrent()
                caller.cancel()
                runCurrent()
                assertWarnings(0)

                committed.complete(Unit)
                caller.join()

                assertWarnings(1)
            }
        }

    @Test
    fun `a waiting coroutine gets the failure and nothing is logged, also when its block failed`() =
        runTest {
            remoteCaches(store, logger = logger).use { caches ->
                val cache = kotlinCache(caches)

                val refused = runCatching { cache.write(KEY, OTHER_KEY) { } }.exceptionOrNull()
                val failed = runCatching { cache.write(KEY) { error("block") } }.exceptionOrNull()

                assertTrue(refused is SmartCacheException, "$refused")
                assertEquals(1, failed?.suppressed?.size)
                assertWarnings(0)
            }
        }

    private companion object {
        const val KEY = "key-4711"
        const val OTHER_KEY = "key-4712"
        val TTL: Duration = Duration.ofMinutes(10)
        val TTL_KOTLIN = kotlin.time.Duration.parse("10m")
    }
}
