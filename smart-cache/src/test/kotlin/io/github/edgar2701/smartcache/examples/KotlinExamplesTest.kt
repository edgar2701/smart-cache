// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.CapturingLogger
import io.github.edgar2701.smartcache.InMemoryBusHub
import io.github.edgar2701.smartcache.InMemoryL2Store
import io.github.edgar2701.smartcache.L2Op
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.testRuntime
import io.github.edgar2701.smartcache.tieredCaches
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Runs the Kotlin examples of the README. `remote` and `tiered` run over an in-memory L2 and bus, with the real clock;
 * their `connect...` functions need a Valkey and are only compiled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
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
    fun `the listener passes a refused deletion and an outage to the application`() =
        runTest {
            val calls = mutableListOf<String>()
            val listener =
                CacheListener(
                    refusedChanges = { cache, refused, untracked, waiting ->
                        calls += "refused $cache $refused $untracked $waiting"
                    },
                    outageStarted = { calls += "outage $it" },
                    outageEnded = { calls += "outage over" },
                )
            val store = InMemoryL2Store().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }
            val runtime = testRuntime(listener = listener)
            tieredCaches(store, InMemoryBusHub().bus(), runtime = runtime).use { caches ->
                val users = caches.cache<Long, User>("users", source = { null }) { ttl = 10.minutes }

                assertEquals("saved", users.write(42) { "saved" })
                runCurrent()
                assertEquals(listOf("refused users 1 0 1"), calls)

                calls.clear()
                store.failAll(L2Op.GET)
                store.failAll(L2Op.PROBE)
                users.get(1)
                runCurrent()
                store.stopFailing(L2Op.GET)
                store.stopFailing(L2Op.PROBE)
                advanceTimeBy(5.seconds)
                runCurrent()

                assertEquals(listOf("outage TimeoutException", "outage over"), calls)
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

    @Test
    fun `the application reads the new value after save and asks the source only when it must`() {
        val repository = CountingRepository()
        val store = InMemoryL2Store()
        val bus = InMemoryBusHub()
        SmartCaches(CacheRuntime(logger = CapturingLogger()), store, "my-app", bus = bus.bus("my-app:inv")).use { caches ->
            val users = UserService(caches, repository)
            runBlocking {
                assertEquals(User(42, "Alan"), users.find(42))
                assertEquals(User(42, "Alan"), users.find(42))
                assertEquals(1, repository.finds.get())

                users.save(User(42, "Ada"))

                assertEquals(User(42, "Ada"), users.find(42))
                assertEquals(null, users.find(7))
            }
        }
        assertEquals(3, repository.finds.get())
        assertEquals(1, repository.saves.get())
        assertEquals(listOf("my-app:inv"), bus.published.map { it.first })
    }

    @Test
    fun `the listener of the application prints the three events without keys`() {
        val printed = ByteArrayOutputStream()
        val original = System.err
        System.setErr(PrintStream(printed, true))
        try {
            runTest {
                val store = InMemoryL2Store().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }
                val runtime = testRuntime(listener = AlertListener)
                tieredCaches(store, InMemoryBusHub().bus(), runtime = runtime).use { caches ->
                    val users = caches.cache<String, String>("users", source = { null }) { ttl = 10.minutes }
                    users.write("secret-key") {}
                    runCurrent()
                    store.failAll(L2Op.GET)
                    store.failAll(L2Op.PROBE)
                    users.get("other-secret-key")
                    runCurrent()
                    store.stopFailing(L2Op.GET)
                    store.stopFailing(L2Op.PROBE)
                    advanceTimeBy(5.seconds)
                    runCurrent()
                }
            }
        } finally {
            System.setErr(original)
        }
        val lines = printed.toString().lines().filter { it.isNotEmpty() }
        assertEquals(
            listOf("users: 1 refused, 0 untracked, 1 waiting", "Valkey is down: TimeoutException", "Valkey is back"),
            lines,
        )
        assertFalse(printed.toString().contains("secret-key"))
    }
}
