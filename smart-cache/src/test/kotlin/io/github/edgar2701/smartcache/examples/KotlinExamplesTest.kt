// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.AppLog
import io.github.edgar2701.smartcache.CapturingLogger
import io.github.edgar2701.smartcache.InMemoryBusHub
import io.github.edgar2701.smartcache.InMemoryL2Store
import io.github.edgar2701.smartcache.InvalidationFailedException
import io.github.edgar2701.smartcache.L2Op
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.internal.CacheRuntime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the Kotlin examples of the README. `remote` and `tiered` run over an in-memory L2 and bus, with the real clock;
 * their `connect...` functions need a Valkey and are only compiled.
 */
class KotlinExamplesTest {
    private class CountingRepository : UserRepository {
        private val data = mutableMapOf(42L to User(42, "Alan"))
        val finds = AtomicInteger()
        val saves = AtomicInteger()

        override fun find(id: Long): User? {
            finds.incrementAndGet()
            return data[id]
        }

        override fun save(user: User) {
            saves.incrementAndGet()
            data[user.id] = user
        }
    }

    @Test
    fun `write keeps the result of the block when Valkey refuses the delete`() {
        val store = InMemoryL2Store().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }
        var saves = 0
        SmartCaches(CacheRuntime(logger = CapturingLogger()), store, "my-app").use { caches ->
            val users = caches.cache<Long, User>("users", source = { null }) { ttl = 10.minutes }

            val logged =
                AppLog.during {
                    val saved = runBlocking { saveUser(users, 42) { User(42, "Ada").also { saves++ } } }
                    assertEquals(User(42, "Ada"), saved)
                }

            // The stack trace and the cause are what tell why Valkey refused: the message alone does not.
            assertInstanceOf(InvalidationFailedException::class.java, logged.single().thrown)
            assertEquals(1, saves)
            assertThrows<IllegalStateException> { runBlocking { saveUser(users, 42) { error("the source failed") } } }
        }
    }

    /** The exception of a `write` inside the block says nothing of the block: it was cut short. */
    @Test
    fun `write inside the block that Valkey refuses is not taken for a completed block`() {
        val store = InMemoryL2Store().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }
        SmartCaches(CacheRuntime(logger = CapturingLogger()), store, "my-app").use { caches ->
            val users = caches.cache<Long, User>("users", source = { null }) { ttl = 10.minutes }
            val others = caches.cache<Long, User>("others", source = { null }) { ttl = 10.minutes }
            var finished = false

            assertThrows<InvalidationFailedException> {
                runBlocking {
                    saveUser(users, 42) {
                        others.write(1) { }
                        finished = true
                        User(42, "Ada")
                    }
                }
            }
            assertEquals(false, finished)
        }
    }

    @Test
    fun local() {
        val repository = CountingRepository()
        runBlocking { localExample(repository) }
        // The first get and the one after write; after invalidate there is only a put.
        assertEquals(2, repository.finds.get())
        assertEquals(1, repository.saves.get())
    }

    @Test
    fun remote() {
        val repository = CountingRepository()
        val store = InMemoryL2Store()
        SmartCaches(CacheRuntime(logger = CapturingLogger()), store, "my-app").use { caches ->
            runBlocking { remoteExample(caches, repository) }
        }
        assertEquals(2, repository.finds.get())
        assertEquals(setOf("my-app:users:42"), store.keys)
    }

    @Test
    fun tiered() {
        val repository = CountingRepository()
        val store = InMemoryL2Store()
        val bus = InMemoryBusHub()
        SmartCaches(CacheRuntime(logger = CapturingLogger()), store, "my-app", bus = bus.bus("my-app:inv")).use { caches ->
            runBlocking { tieredExample(caches, repository) }
        }
        assertEquals(2, repository.finds.get())
        assertEquals(listOf("my-app:inv"), bus.published.map { it.first })
    }
}
