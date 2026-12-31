// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.OutageEndedEvent
import io.github.edgar2701.smartcache.OutageStartedEvent
import io.github.edgar2701.smartcache.RefusedChangesEvent
import io.github.edgar2701.smartcache.SmartCacheListener
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// Pass these to your metrics or alerts. No keys come in them.
object AlertListener : SmartCacheListener {
    override fun onRefusedChanges(event: RefusedChangesEvent) =
        with(event) { System.err.println("$cacheName: $refused refused, $untracked untracked, $waiting waiting") }

    override fun onOutageStarted(event: OutageStartedEvent) = System.err.println("Valkey is down: ${event.reason}")

    override fun onOutageEnded(event: OutageEndedEvent) = System.err.println("Valkey is back")
}

class UserService(
    caches: SmartCaches,
    private val repository: UserRepository,
) {
    private val users =
        caches.cache<Long, User>("users", source = { withContext(Dispatchers.IO) { repository.find(it) } }) {
            ttl = 10.minutes // lifetime in Valkey
            localTtl = 30.seconds // lifetime in memory
            loadTimeout = 3.seconds // maximum time of one call to the source
        }

    suspend fun find(id: Long) = users.get(id)

    suspend fun save(user: User) = users.write(user.id) { withContext(Dispatchers.IO) { repository.save(user) } }
}

fun main() {
    val url = requireNotNull(System.getenv("VALKEY_URL")) { "Set VALKEY_URL=redis://localhost:6379" }
    val caches = SmartCaches.tiered(ValkeyConfig.fromUrl(url), "my-app", AlertListener)
    Runtime.getRuntime().addShutdownHook(Thread { caches.close() })
    val repository =
        object : UserRepository {
            private val rows = ConcurrentHashMap(mapOf(42L to User(42, "Alan")))

            override fun find(id: Long) = rows[id]

            override fun save(user: User) = rows.set(user.id, user)
        }
    val users = UserService(caches, repository)
    runBlocking {
        println(users.find(42))
        users.save(User(42, "Ada"))
        println(users.find(42))
    }
}
