// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.functional

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The external API: one text per key, read with GET and changed with POST. It lives in the process of the test, which
 * can look at its data, count the reads of each instance and hold the answers to the reads of a key.
 */
internal class FakeApi : AutoCloseable {
    private val values = ConcurrentHashMap<String, String>()
    private val reads = ConcurrentHashMap<Pair<String, String>, AtomicInteger>()
    private val held = ConcurrentHashMap<String, CountDownLatch>()
    private val threads: ExecutorService = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 256)

    val url: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = threads
        server.createContext("/items/") { exchange ->
            val key = exchange.requestURI.path.substringAfterLast('/')
            if (exchange.requestMethod == "POST") {
                values[key] = exchange.requestBody.readBytes().decodeToString()
                exchange.answer(200, "")
            } else {
                counter(exchange.requestHeaders.getFirst(INSTANCE_HEADER), key).incrementAndGet()
                val released = held[key]?.await(HOLD_LIMIT_SECONDS, TimeUnit.SECONDS) ?: true
                val value = values[key]
                when {
                    !released -> exchange.answer(503, "")
                    value == null -> exchange.answer(404, "")
                    else -> exchange.answer(200, value)
                }
            }
        }
        server.start()
    }

    private fun counter(
        instance: String,
        key: String,
    ) = reads.computeIfAbsent(instance to key) { AtomicInteger() }

    operator fun set(
        key: String,
        value: String,
    ) {
        values[key] = value
    }

    operator fun get(key: String): String? = values[key]

    /** Reads of [key] that [instance] has made. */
    fun reads(
        instance: Instance,
        key: String,
    ): Int = counter(instance.id, key).get()

    /** Reads of [key] that every instance has made. */
    fun reads(key: String): Int = reads.entries.filter { it.key.second == key }.sumOf { it.value.get() }

    /** Leaves the reads of [key] without an answer until [release]. */
    fun hold(key: String) {
        held[key] = CountDownLatch(1)
    }

    fun release(key: String) {
        held.remove(key)?.countDown()
    }

    override fun close() {
        held.keys.toList().forEach(::release)
        server.stop(0)
        threads.shutdownNow()
    }

    private companion object {
        /** Below the default `loadTimeout`: a test that forgets to release fails with the answer 503. */
        const val HOLD_LIMIT_SECONDS = 25L
    }
}
