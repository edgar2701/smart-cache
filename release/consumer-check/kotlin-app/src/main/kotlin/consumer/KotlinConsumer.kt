// SPDX-License-Identifier: Apache-2.0
package consumer

import io.github.edgar2701.smartcache.OutageStartedEvent
import io.github.edgar2701.smartcache.RefusedChangesEvent
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCacheListener
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class User(
    @ProtoNumber(1) val id: Long,
    @ProtoNumber(2) val name: String,
)

/** The source of truth: one user, and how many times it was read. */
private class Database {
    val name = AtomicReference("Ada")
    val reads = AtomicInteger()

    fun find(id: Long): User {
        reads.incrementAndGet()
        return User(id, name.get())
    }
}

private fun SmartCaches.users(database: Database): SmartCache<Long, User> =
    cache<Long, User>("users", source = { database.find(it) }) {
        // Long: what an instance drops before these times, it drops because it was told to.
        ttl = 10.minutes
    }

private fun expect(
    condition: Boolean,
    what: String,
) = check(condition) { "Kotlin: $what" }

private suspend fun oneInstance(
    mode: String,
    caches: SmartCaches,
) {
    val database = Database()
    val users = caches.users(database)
    expect(users.get(1) == User(1, "Ada"), "$mode: first read")
    expect(users.get(1) == User(1, "Ada") && database.reads.get() == 1, "$mode: the second read is cached")
    users.write(1) { database.name.set("Grace") }
    expect(users.get(1) == User(1, "Grace") && database.reads.get() == 2, "$mode: write invalidates")
}

private suspend fun twoInstances(
    mode: String,
    first: SmartCaches,
    second: SmartCaches,
) {
    val database = Database()
    val a = first.users(database)
    val b = second.users(database)
    a.get(2)
    expect(b.get(2) == User(2, "Ada") && database.reads.get() == 1, "$mode: the other instance reads it from Valkey")
    a.write(2) { database.name.set("Grace") }
    // The notice of tiered takes a moment.
    withTimeout(10.seconds) {
        while (b.get(2).let { it == null || it.name != "Grace" }) delay(20)
    }
}

/** What the listener of an instance was told. */
private class Events : SmartCacheListener {
    val outages = LinkedBlockingQueue<OutageStartedEvent>()
    val refusals = LinkedBlockingQueue<RefusedChangesEvent>()

    override fun onOutageStarted(event: OutageStartedEvent) {
        outages.add(event)
    }

    override fun onRefusedChanges(event: RefusedChangesEvent) {
        refusals.add(event)
    }
}

/** One instance configured from a URL, with a listener that a healthy run tells nothing. */
private suspend fun fromUrlWithListener(
    mode: String,
    create: (ValkeyConfig, String, SmartCacheListener) -> SmartCaches,
) {
    val config = ValkeyConfig.fromUrl("redis://127.0.0.1:" + System.getenv("VALKEY_PORT"))
    val events = Events()
    create(config, "consumer-kotlin-$mode-url-${UUID.randomUUID()}", events).use { oneInstance("$mode from a URL", it) }
    expect(events.outages.isEmpty(), "$mode: the listener was told of an outage")
    expect(events.refusals.isEmpty(), "$mode: the listener was told of refused changes")
}

/** No server: the instance starts in outage mode, reads from the source and tells the listener. */
private suspend fun noServer() {
    val port = ServerSocket(0).use { it.localPort }
    val events = Events()
    val config = ValkeyConfig.fromUrl("redis://127.0.0.1:$port")
    SmartCaches.tiered(config, "consumer-kotlin-down", events).use { caches ->
        expect(caches.users(Database()).get(1) == User(1, "Ada"), "no server: read from the source")
        val event = events.outages.poll(10, TimeUnit.SECONDS)
        expect(event != null && event.atStartup, "no server: the listener was not told of an outage at startup")
    }
}

fun main() =
    runBlocking {
        SmartCaches.local().use { oneInstance("local", it) }

        val config = ValkeyConfig.host("127.0.0.1").withPort(System.getenv("VALKEY_PORT").toInt()).withTls(false)
        val remotePrefix = "consumer-kotlin-remote-${UUID.randomUUID()}"
        SmartCaches.remote(config, remotePrefix).use { first ->
            SmartCaches.remote(config, remotePrefix).use { second ->
                twoInstances("remote", first, second)
            }
        }
        SmartCaches.remote(config, "$remotePrefix-one").use { oneInstance("remote", it) }

        val tieredPrefix = "consumer-kotlin-tiered-${UUID.randomUUID()}"
        SmartCaches.tiered(config, tieredPrefix).use { first ->
            SmartCaches.tiered(config, tieredPrefix).use { second ->
                twoInstances("tiered", first, second)
            }
        }
        SmartCaches.tiered(config, "$tieredPrefix-one").use { oneInstance("tiered", it) }
        fromUrlWithListener("remote") { url, prefix, listener -> SmartCaches.remote(url, prefix, listener) }
        fromUrlWithListener("tiered") { url, prefix, listener -> SmartCaches.tiered(url, prefix, listener) }
        noServer()
        println("Kotlin consumer: local, remote and tiered OK")
    }
