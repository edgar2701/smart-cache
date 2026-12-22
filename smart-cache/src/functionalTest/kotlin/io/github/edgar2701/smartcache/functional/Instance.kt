// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.functional

import io.github.edgar2701.smartcache.valkey.awaitCondition
import java.io.IOException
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
    private var killed = false

    init {
        Thread({ process.inputStream.bufferedReader().useLines { lines -> lines.forEach { output += it } } }, "output-$id")
            .apply { isDaemon = true }
            .start()
        try {
            awaitCondition("instance $id is ready or has ended", timeout = 60.seconds) { readyLine() != null || !process.isAlive }
            val ready = readyLine() ?: throw AssertionError("it ended before being ready")
            base = "http://127.0.0.1:${ready.removePrefix(READY)}"
        } catch (failure: Throwable) {
            process.destroyForcibly()
            throw AssertionError("instance $id did not start:\n${output.joinToString("\n")}", failure)
        }
    }

    private fun readyLine(): String? = output.firstOrNull { it.startsWith(READY) }

    /** What `get` returns in this instance; any answer other than 200 fails with the output of the process. */
    fun read(
        cache: CacheName,
        key: String,
    ): String = call(request("/${cache.path}/$key").GET())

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
        call(request("/${cache.path}/$key").POST(HttpRequest.BodyPublishers.ofString(value)))
    }

    /** Calls to `get` that have not returned yet. */
    fun reading(): Int = call(request("/reading").GET()).toInt()

    private fun request(path: String) = HttpRequest.newBuilder(URI("$base$path")).timeout(Duration.ofSeconds(40))

    /** An instance that does not answer fails at once, with its output: no wait should hide it. */
    private fun call(request: HttpRequest.Builder): String =
        try {
            body(http.send(request.build(), TEXT))
        } catch (failure: IOException) {
            throw AssertionError("instance $id (alive: ${process.isAlive}) did not answer:\n${output.joinToString("\n")}", failure)
        }

    private fun body(response: HttpResponse<String>): String {
        if (response.statusCode() == 200) return response.body()
        throw AssertionError(
            "instance $id answered ${response.statusCode()} to ${response.uri()}: ${response.body()}\n${output.joinToString("\n")}",
        )
    }

    /** Ends the process without letting it close anything, like a crash. */
    fun kill() {
        killed = true
        process.destroyForcibly()
        check(process.waitFor(20, TimeUnit.SECONDS)) { "instance $id is still alive after being killed" }
    }

    /** Lets the instance close its caches and end by itself. Fails if it does not, or if it had ended before. */
    override fun close() {
        if (killed) return
        val alive = process.isAlive
        runCatching { process.outputStream.close() }
        val ended = process.waitFor(30, TimeUnit.SECONDS)
        if (!ended) process.destroyForcibly()
        if (alive && ended && process.exitValue() == 0) return
        val how =
            if (!alive) {
                "had crashed"
            } else if (!ended) {
                "did not end by itself"
            } else {
                "ended with ${process.exitValue()}"
            }
        throw AssertionError("instance $id $how:\n${output.joinToString("\n")}")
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
