// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * What the child JVM of [WrongPasswordLogsTest] runs: connect to a server with a wrong password and print the exception
 * chain. GLIDE's native core writes straight to file descriptors 1 and 2, which only a separate process can capture.
 * A fourth argument, if any, is the level of the log of the Valkey client.
 */
internal object WrongPasswordProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val (host, port, password) = args
        args.getOrNull(3)?.let { SmartCaches.setValkeyClientLog(System.Logger.Level.valueOf(it)) }
        println("PROBE-START")
        try {
            SmartCaches
                .remote(
                    ValkeyConfig
                        .host(host)
                        .withPort(port.toInt())
                        .withPassword(password)
                        .withTls(false),
                    "app",
                ).close()
            println("PROBE-UNEXPECTED-CONNECTED")
        } catch (failure: SmartCacheException) {
            println("PROBE-CONNECT-FAILED")
            generateSequence<Throwable>(failure) { it.cause }.forEach { error ->
                println("${error.javaClass.name}: ${error.message}")
                error.stackTrace.forEach { println("    at $it") }
                error.suppressed.forEach { println("suppressed ${it.javaClass.name}: ${it.message}") }
            }
        }
    }
}

/** A wrong password appears in no exception, no `System.Logger` message and no stdout or stderr of the process. */
class WrongPasswordLogsTest {
    @Test
    fun `a wrong password is in no exception, no log and no output of the process`() {
        connectWithAWrongPassword()
    }

    @Test
    fun `a wrong password is in no output of the process with the client log at INFO`() {
        val output = connectWithAWrongPassword("INFO")

        assertTrue(" INFO" in output, "no line of the client at INFO:\n${output.takeLast(2000)}")
    }

    /** What the probe wrote, checked to hold neither password. */
    private fun connectWithAWrongPassword(vararg level: String): String {
        val right = "right-" + UUID.randomUUID()
        val wrong = "wrong-" + UUID.randomUUID()
        StandaloneValkey.start(password = right).use { valkey ->
            // Every System.Logger message of the library, at any level, goes to stderr through java.util.logging.
            val logging = File.createTempFile("smartcache-logging", ".properties")
            try {
                logging.writeText("handlers=java.util.logging.ConsoleHandler\n.level=ALL\njava.util.logging.ConsoleHandler.level=ALL\n")
                val java = File(System.getProperty("java.home"), "bin/java").path
                val process =
                    ProcessBuilder(
                        java,
                        "-Djava.util.logging.config.file=${logging.path}",
                        "-cp",
                        System.getProperty("java.class.path"),
                        WrongPasswordProbe::class.java.name,
                        "127.0.0.1",
                        "${valkey.port}",
                        wrong,
                        *level,
                    ).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().readText()
                assertTrue(process.waitFor(120, TimeUnit.SECONDS), "the probe JVM did not finish")

                assertEquals(0, process.exitValue(), "the probe JVM failed:\n${output.takeLast(2000)}")
                assertTrue("PROBE-CONNECT-FAILED" in output, "the connection was expected to fail:\n${output.takeLast(2000)}")
                assertFalse(wrong in output, "the wrong password is in the output of the process")
                assertFalse(right in output, "the right password is in the output of the process")
                return output
            } finally {
                logging.delete()
            }
        }
    }
}
