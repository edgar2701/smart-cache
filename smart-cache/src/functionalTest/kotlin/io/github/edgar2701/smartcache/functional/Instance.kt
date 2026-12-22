// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.functional

import io.github.edgar2701.smartcache.valkey.awaitCondition
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/** A Java process that runs [InstanceApp], called by HTTP on the loopback. */
internal class Instance private constructor(
    val id: String,
    private val process: Process,
) : AutoCloseable {
    private val output = CopyOnWriteArrayList<String>()
    private val base: String

    init {
        Thread({ process.inputStream.bufferedReader().useLines { lines -> lines.forEach { output += it } } }, "output-$id")
            .apply { isDaemon = true }
            .start()
        try {
            awaitCondition("instance $id is ready or has ended", timeout = 60.seconds) { readyLine() != null || !process.isAlive }
            val ready = readyLine() ?: throw AssertionError("instance $id did not start:\n${output.joinToString("\n")}")
            base = "http://127.0.0.1:${ready.removePrefix(READY)}"
        } catch (failure: Throwable) {
            process.destroyForcibly()
            throw failure
        }
    }

    private fun readyLine(): String? = output.firstOrNull { it.startsWith(READY) }

    /** What `get` returns in this instance; any answer other than 200 fails with the output of the process. */
    fun read(
        cache: CacheName,
        key: String,
    ): String = body(http.send(request("/${cache.path}/$key").GET().build(), TEXT))

    fun readAsync(
        cache: CacheName,
        key: String,
    ): CompletableFuture<String> = http.sendAsync(request("/${cache.path}/$key").GET().build(), TEXT).thenApply(::body)

    /** Changes [key] in the API through `write`. */
    fun write(
        cache: CacheName,
        key: String,
        value: String,
    ) {
        body(http.send(request("/${cache.path}/$key").POST(HttpRequest.BodyPublishers.ofString(value)).build(), TEXT))
    }

    /** Calls to `get` that have not returned yet. */
    fun reading(): Int = body(http.send(request("/reading").GET().build(), TEXT)).toInt()

    private fun request(path: String) = HttpRequest.newBuilder(URI("$base$path")).timeout(Duration.ofSeconds(40))

    private fun body(response: HttpResponse<String>): String {
        if (response.statusCode() == 200) return response.body()
        throw AssertionError(
            "instance $id answered ${response.statusCode()} to ${response.uri()}: ${response.body()}\n${output.joinToString("\n")}",
        )
    }

    /** Ends the process without letting it close anything, like a crash. */
    fun kill() {
        process.destroyForcibly()
        check(process.waitFor(20, TimeUnit.SECONDS)) { "instance $id is still alive after being killed" }
    }

    /** Lets the instance close its caches and end by itself; kills it, and fails, if it does not. */
    override fun close() {
        if (!process.isAlive) return
        process.outputStream.close()
        if (process.waitFor(30, TimeUnit.SECONDS)) return
        process.destroyForcibly()
        throw AssertionError("instance $id did not end by itself:\n${output.joinToString("\n")}")
    }

    companion object {
        private val TEXT = HttpResponse.BodyHandlers.ofString()
        private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

        fun start(
            id: String,
            valkeyPort: Int,
            prefix: String,
            apiUrl: String,
        ): Instance {
            val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
            // Set by the Gradle task: the classpath of the tests has the library, its dependencies and InstanceApp.
            val classpath = checkNotNull(System.getProperty("smartcache.instanceClasspath")) { "run it with ./gradlew functionalTest" }
            val command = listOf(java, "-Xmx256m", "-cp", classpath, InstanceApp::class.java.name, id, "$valkeyPort", prefix, apiUrl)
            return Instance(id, ProcessBuilder(command).redirectErrorStream(true).start())
        }
    }
}
