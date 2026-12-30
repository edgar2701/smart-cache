// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

/**
 * What the child JVM of [ClientLogValkeyTest] runs: set the log of the Valkey client, connect `remote` and `tiered`, use
 * them and close them. It writes only to standard error: standard output is the client's alone.
 *
 * The mode is the level, or `FILE`: connect first at the default level, and then send the log to a file at `INFO`.
 */
internal object HealthyClientLogProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val (port, password, mode) = args
        val config =
            ValkeyConfig
                .host("127.0.0.1")
                .withPort(port.toInt())
                .withPassword(password)
                .withTls(false)
        if (mode == "FILE") {
            connect(config, "first")
            SmartCaches.setValkeyClientLog(System.Logger.Level.INFO, "client.log")
        } else {
            SmartCaches.setValkeyClientLog(System.Logger.Level.valueOf(mode))
        }
        connect(config, "second")
        System.err.println("PROBE-END")
    }

    private fun connect(
        config: ValkeyConfig,
        key: String,
    ) {
        listOf(SmartCaches.remote(config, "app"), SmartCaches.tiered(config, "app")).forEach { caches ->
            caches.use {
                val cache = it.cache<String, String>("values", source = { "source" }) { ttl = 10.minutes }
                runBlocking { cache.put(key, "stored") }
            }
        }
    }
}

/** The log of the Valkey client with a server that answers (PLAN §8). */
class ClientLogValkeyTest {
    private class Output(
        val stdout: String,
        val stderr: String,
        val logFiles: String,
    )

    @Test
    fun `with OFF a client that connects and closes writes nothing to standard output`() {
        val output = probe("OFF")

        assertEquals("", output.stdout.trim())
    }

    @Test
    fun `with INFO the client writes its connection, without the password`() {
        val output = probe("INFO")

        assertTrue("INFO" in output.stdout, "no line at INFO:\n${output.stdout.takeLast(2000)}")
    }

    @Test
    fun `with a file, set after a client was created, the lines go to the file`() {
        val output = probe("FILE")

        assertEquals("", output.stdout.trim())
        assertTrue("INFO" in output.logFiles, "no line at INFO in the file:\n${output.logFiles.takeLast(2000)}")
    }

    /** Runs [HealthyClientLogProbe] and checks that the password is in nothing that it wrote. */
    private fun probe(mode: String): Output {
        val password = UUID.randomUUID().let { "right-$it" }
        StandaloneValkey.start(password = password).use { valkey ->
            val work = Files.createTempDirectory("smartcache-client-log").toFile()
            val stdout = File.createTempFile("smartcache-client-log", ".out")
            val stderr = File.createTempFile("smartcache-client-log", ".err")
            try {
                val builder =
                    ProcessBuilder(
                        File(System.getProperty("java.home"), "bin/java").path,
                        "-cp",
                        System.getProperty("java.class.path"),
                        HealthyClientLogProbe::class.java.name,
                        "${valkey.port}",
                        password,
                        mode,
                    ).directory(work)
                        .redirectOutput(stdout)
                        .redirectError(stderr)
                builder.environment().remove("GLIDE_LOG_DIR")
                val process = builder.start()
                val finished = process.waitFor(120, TimeUnit.SECONDS)
                if (!finished) process.destroyForcibly()
                val output =
                    Output(
                        stdout.readText(),
                        stderr.readText(),
                        work
                            .resolve("glide-logs")
                            .listFiles()
                            .orEmpty()
                            .joinToString("\n") { it.readText() },
                    )
                assertTrue(finished, "the probe JVM did not finish")
                assertEquals(0, process.exitValue(), "the probe JVM failed:\n${output.stderr.takeLast(3000)}")
                assertTrue("PROBE-END" in output.stderr, "the probe did not reach its end:\n${output.stderr.takeLast(3000)}")
                for (text in listOf(output.stdout, output.stderr, output.logFiles)) {
                    assertFalse(password in text, "the password is in the output of the process")
                }
                return output
            } finally {
                stdout.delete()
                stderr.delete()
                work.deleteRecursively()
            }
        }
    }
}
