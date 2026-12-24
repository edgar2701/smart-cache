// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.functional

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The two caches of an instance. They differ only in how long their entries live in memory. */
internal enum class CacheName(
    val path: String,
    val memoryTtl: Duration,
) {
    /** Expires within a test: for what must happen when the memory of an instance expires. */
    SHORT("short", 3.seconds),

    /** Outlives every wait of a test: a new value seen here comes from a notice or a recovery, never from expiry. */
    LONG("long", 20.minutes),
}

/** The line an instance prints when it can be called; its HTTP port follows. */
internal const val READY = "READY "

/** The header with which an instance tells the fake API who is asking. */
internal const val INSTANCE_HEADER = "X-Instance"

/**
 * A minimal service that uses the library as an application would, with its public API only: `tiered` mode, reads
 * through `get` and changes through `write`, with an external HTTP API as the source of truth.
 *
 * Arguments: instance id, Valkey port, key prefix, base URL of the API. It runs until its standard input ends, so it
 * never outlives the test that started it.
 */
internal object InstanceApp {
    @JvmStatic
    fun main(args: Array<String>) {
        val (id, valkeyPort, prefix, api) = args
        val source = ApiClient(id, api)
        val caches =
            SmartCaches.tiered(
                ValkeyConfig
                    .host("127.0.0.1")
                    .withPort(valkeyPort.toInt())
                    .withTls(false)
                    .withRequestTimeout(java.time.Duration.ofSeconds(1)),
                prefix,
            )
        val byPath =
            CacheName.values().associate { name ->
                name.path to
                    caches.cache<String, String>(name.path, source = source::read) {
                        ttl = 30.minutes
                        localTtl = name.memoryTtl
                        outageTtl = name.memoryTtl
                    }
            }
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 256)
        // One thread per request: the burst needs every read waiting at the same time.
        server.executor = Executors.newCachedThreadPool()
        val reading = AtomicInteger()
        server.createContext("/reading") { exchange -> exchange.answer(200, reading.get().toString()) }
        byPath.forEach { (path, cache) ->
            server.createContext("/$path/") { exchange -> exchange.serve(cache, source, reading) }
        }
        server.start()
        println("$READY${server.address.port}")

        while (System.`in`.read() != -1) Unit
        server.stop(0)
        caches.close()
        exitProcess(0)
    }

    private fun HttpExchange.serve(
        cache: SmartCache<String, String>,
        source: ApiClient,
        reading: AtomicInteger,
    ) {
        val key = requestURI.path.substringAfterLast('/')
        try {
            if (requestMethod == "POST") {
                val value = requestBody.readBytes().decodeToString()
                runBlocking { cache.write(key) { source.write(key, value) } }
                answer(200, "")
            } else {
                reading.incrementAndGet()
                val value =
                    try {
                        runBlocking { cache.get(key) }
                    } finally {
                        reading.decrementAndGet()
                    }
                if (value == null) answer(404, "") else answer(200, value)
            }
        } catch (failure: Exception) {
            answer(500, failure.toString())
        }
    }
}

/** The base URL of a server of the test, on the loopback. */
internal fun loopbackUrl(port: Int): String = URI("http", null, "127.0.0.1", port, null, null, null).toString()

/** Sends the whole answer and closes the exchange. */
internal fun HttpExchange.answer(
    status: Int,
    body: String,
) {
    try {
        val bytes = body.encodeToByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.write(bytes)
    } finally {
        close()
    }
}

/** The client of the external API inside an instance: the source of truth of its caches. */
private class ApiClient(
    private val id: String,
    private val base: String,
) {
    private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

    fun read(key: String): String? {
        val response = http.send(request(key).GET().build(), HttpResponse.BodyHandlers.ofString())
        return when (response.statusCode()) {
            200 -> response.body()
            404 -> null
            else -> error("the API answered ${response.statusCode()} to a read")
        }
    }

    fun write(
        key: String,
        value: String,
    ) {
        val response =
            http.send(
                request(key).POST(HttpRequest.BodyPublishers.ofString(value)).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        check(response.statusCode() == 200) { "the API answered ${response.statusCode()} to a write" }
    }

    private fun request(key: String) = HttpRequest.newBuilder(URI("$base/items/$key")).header(INSTANCE_HEADER, id)
}
