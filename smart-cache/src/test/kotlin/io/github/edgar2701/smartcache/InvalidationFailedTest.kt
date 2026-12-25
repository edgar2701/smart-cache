// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.DefaultSmartCachesAsync
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import kotlin.coroutines.cancellation.CancellationException

/** `write` and `writeAll` throw [InvalidationFailedException] only when their block completed (PLAN §3.1). */
@OptIn(ExperimentalCoroutinesApi::class)
class InvalidationFailedTest {
    private val store = InMemoryL2Store().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }

    private fun TestScope.modes(): List<SmartCaches> = listOf(remoteCaches(store), tieredCaches(store, InMemoryBusHub().bus()))

    private fun SmartCaches.strings() = cache<String, String>("c", source = { "source" }) { ttl = kotlin.time.Duration.parse("10m") }

    private fun assertInvalidationFailed(error: Throwable?) {
        assertEquals(InvalidationFailedException::class.java, error?.javaClass, "$error")
        val message = error!!.message!!
        assertTrue("RequestException" in message, message)
        assertFalse(KEY in message || OTHER_KEY in message || RESULT in message, message)
    }

    @Test
    fun `a refused delete after a completed block, with one key and with several`() =
        runTest {
            for (caches in modes()) {
                caches.use {
                    var runs = 0
                    val one = runCatching { it.strings().write(KEY) { RESULT.also { runs++ } } }.exceptionOrNull()

                    assertInvalidationFailed(one)
                    assertEquals(1, runs)
                }
            }
            for (caches in modes()) {
                caches.use {
                    val several = runCatching { it.strings().write(KEY, OTHER_KEY) { RESULT } }.exceptionOrNull()

                    assertInvalidationFailed(several)
                    assertEquals(1, several!!.suppressed.size, "the failure of the other key")
                }
            }
        }

    @Test
    fun `a block that fails or is cancelled keeps its own error, with the refusal suppressed`() =
        runTest {
            for (caches in modes()) {
                caches.use {
                    val cache = it.strings()
                    for (thrown in listOf(IllegalStateException("block"), CancellationException("block"))) {
                        val error = runCatching { cache.write(KEY) { throw thrown } }.exceptionOrNull()

                        assertSame(thrown.javaClass, error?.javaClass)
                        assertEquals(listOf(SmartCacheException::class.java), thrown.suppressed.map { s -> s.javaClass })
                    }
                }
            }
        }

    @Test
    fun `put and invalidate throw a plain SmartCacheException`() =
        runTest {
            store.failAll(L2Op.SET, InMemoryL2Store.rejected())
            for (caches in modes()) {
                caches.use {
                    val invalidated = runCatching { it.strings().invalidate(KEY) }.exceptionOrNull()
                    val put = runCatching { it.strings("d").put(KEY, RESULT) }.exceptionOrNull()

                    assertEquals(SmartCacheException::class.java, invalidated?.javaClass)
                    assertEquals(SmartCacheException::class.java, put?.javaClass)
                }
            }
        }

    private fun SmartCaches.strings(name: String) =
        cache<String, String>(name, source = { "source" }) {
            ttl =
                kotlin.time.Duration.parse("10m")
        }

    @Test
    fun `a delete with no answer is not a failure of write`() =
        runTest {
            store.failAll(L2Op.DELETE)
            for (caches in modes()) {
                caches.use { assertEquals(RESULT, it.strings().write(KEY) { RESULT }) }
            }
        }

    @Test
    fun `the Java facade gives it as the cause of the CompletionException of write and writeAll`() =
        runTest {
            for (instance in modes()) {
                DefaultSmartCachesAsync(instance, StandardTestDispatcher(testScheduler)).use { facade ->
                    val cache =
                        facade.cache(
                            "c",
                            String::class.java,
                            String::class.java,
                            { CompletableFuture.completedFuture("source") },
                            CacheOptions.ttl(Duration.ofMinutes(10)),
                        )
                    val block = { CompletableFuture.completedFuture(RESULT) }
                    val futures = listOf(cache.write(KEY, block), cache.writeAll(listOf(KEY, OTHER_KEY), block))
                    runCurrent()

                    for (future in futures) {
                        val error = runCatching { future.join() }.exceptionOrNull()

                        assertTrue(error is CompletionException, "$error")
                        // With assertions on, the cause can be a copy of the same class.
                        assertInvalidationFailed(error!!.cause)
                    }
                }
            }
        }

    private companion object {
        const val KEY = "key-4711"
        const val OTHER_KEY = "key-4712"
        const val RESULT = "result-4711"
    }
}
