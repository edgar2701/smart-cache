// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.LoadTimeoutException
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCaches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Callers that block on `Dispatchers.IO`, more than it has threads: with the source on the same threads the loads time
 * out, and with the source of [usersForBlockingCallers] none does. Real threads: virtual time cannot block them.
 */
class BlockingCallerTest {
    private val repository =
        object : UserRepository {
            override fun find(id: Long): User = User(id, "name")

            override fun save(user: User) = Unit
        }

    private val threads = maxOf(64, Runtime.getRuntime().availableProcessors())
    private val callers = threads + 36

    /** How many of [callers] blocking calls on `Dispatchers.IO` timed out, once every thread of it holds one. */
    private fun timedOut(users: SmartCache<Long, User>): Int {
        val allBusy = CountDownLatch(threads)
        return runBlocking {
            (1L..callers)
                .map { id ->
                    CoroutineScope(Dispatchers.IO).async {
                        allBusy.countDown()
                        check(allBusy.await(30, TimeUnit.SECONDS))
                        runCatching { findUser(users, id) }.exceptionOrNull()
                    }
                }.awaitAll()
                .filterNotNull()
                .onEach { check(it is LoadTimeoutException) { "$it" } }
                .size
        }
    }

    @Test
    fun `a source on the threads that block times out`() {
        SmartCaches.local().use { caches ->
            val users =
                caches.cache<Long, User>("users", source = { id -> withContext(Dispatchers.IO) { repository.find(id) } }) {
                    ttl = 10.minutes
                    loadTimeout = 2.seconds
                }

            // No source can run until a load times out; the threads that free may then serve some of the others.
            assertTrue(timedOut(users) > 0)
        }
    }

    @Test
    fun `the source of the example has threads of its own`() {
        SmartCaches.local().use { caches -> assertEquals(0, timedOut(usersForBlockingCallers(caches, repository))) }
    }
}
