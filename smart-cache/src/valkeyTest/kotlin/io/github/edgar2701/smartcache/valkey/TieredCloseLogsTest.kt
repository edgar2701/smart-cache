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
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

/**
 * What the child JVM of [TieredCloseLogsTest] runs: open and close a `tiered` instance, several times. GLIDE's native
 * core writes straight to file descriptor 1, which only a separate process can capture.
 */
internal object TieredCloseProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val (port, cluster) = args
        val user = args.getOrNull(2)
        var config =
            ValkeyConfig
                .host("127.0.0.1")
                .withPort(port.toInt())
                .withTls(false)
                .withCluster(cluster.toBoolean())
        if (user != null) config = config.withCredentials(user, args[3])
        repeat(3) {
            val start = System.nanoTime()
            SmartCaches.tiered(config, "app").use { Thread.sleep(1_000) }
            println("PROBE-MILLIS ${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) - 1_000}")
        }
        // What GLIDE writes for a client that was just closed may come a moment later.
        Thread.sleep(2_000)
        println("PROBE-END")
    }
}

/**
 * What the child JVM of [TieredCloseLogsTest] runs for a Valkey that does not answer: open `tiered`, wait for the test to
 * take the server away (a line on standard input), make one `get` when asked to, so that the instance enters outage mode,
 * and close. It prints how long `close()` took.
 */
internal object TieredCloseWithoutValkeyProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val (port, enterOutage) = args
        val config =
            ValkeyConfig
                .host("127.0.0.1")
                .withPort(port.toInt())
                .withTls(false)
        val caches = SmartCaches.tiered(config, "app")
        val cache = caches.cache<String, String>("values", source = { it }) { ttl = 10.minutes }
        println("PROBE-READY")
        readln()
        if (enterOutage.toBoolean()) runBlocking { cache.get("key") }
        val start = System.nanoTime()
        caches.close()
        println("PROBE-CLOSED ${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)}")
        Thread.sleep(2_000)
        println("PROBE-END")
    }
}

/** Closing `tiered` with a healthy Valkey writes nothing to the output of the process at GLIDE's default log level. */
class TieredCloseLogsTest {
    @Test
    fun `closing tiered writes no error, standalone`() {
        StandaloneValkey.start().use { closesQuietly(it.port, cluster = false) }
    }

    @Test
    fun `closing tiered writes no error, cluster`() {
        ClusterValkey.start().use { closesQuietly(it.port, cluster = true) }
    }

    @Test
    fun `closing tiered writes no error with an ACL user that may unsubscribe`() {
        StandaloneValkey.start().use { valkey ->
            val password = valkey.createUser("+unsubscribe")
            closesQuietly(valkey.port, cluster = false, "app", password)
        }
    }

    /** `UNSUBSCRIBE` is not a permission the library requires: without it GLIDE is refused, once per close. */
    @Test
    fun `closing tiered writes one refusal per close with an ACL user that may not unsubscribe`() {
        StandaloneValkey.start().use { valkey ->
            val password = valkey.createUser()
            val text = closes(valkey.port, cluster = false, "app", password)

            val errors = text.lineSequence().filter { "ERROR" in it }.toList()
            assertEquals(3, errors.size, "one line for each of the three closes:\n${text.takeLast(4000)}")
            assertTrue(errors.all { "Failed to unsubscribe" in it }, text.takeLast(4000))
        }
    }

    /** The ACL user that the README describes for `tiered` with the prefix `app`, plus [extra]; returns its password. */
    private fun StandaloneValkey.createUser(vararg extra: String): String {
        val password = UUID.randomUUID().toString()
        cli(
            "ACL",
            "SETUSER",
            "app",
            "on",
            ">$password",
            "~app:*",
            "resetchannels",
            "&app:inv",
            "-@all",
            "+ping",
            "+info",
            "+get",
            "+set",
            "+del",
            "+publish",
            "+subscribe",
            *extra,
        )
        return password
    }

    @Test
    fun `closing tiered is bounded with a hung Valkey not yet noticed`() {
        closesWithoutValkey(enterOutage = false) { it.pause() }
    }

    @Test
    fun `closing tiered is bounded in outage mode, hung Valkey`() {
        closesWithoutValkey(enterOutage = true) { it.pause() }
    }

    @Test
    fun `closing tiered is bounded in outage mode, stopped Valkey`() {
        closesWithoutValkey(enterOutage = true) { it.stop() }
    }

    private fun closesWithoutValkey(
        enterOutage: Boolean,
        takeAway: (StandaloneValkey) -> Unit,
    ) {
        StandaloneValkey.start().use { valkey ->
            val output = File.createTempFile("smartcache-close", ".log")
            try {
                val process = probe(TieredCloseWithoutValkeyProbe::class.java.name, output, "${valkey.port}", "$enterOutage")
                try {
                    awaitCondition("the probe to be ready:\n${output.readText()}") { "PROBE-READY" in output.readText() }
                    takeAway(valkey)
                    process.outputStream.bufferedWriter().use { it.write("go\n") }
                    assertTrue(process.waitFor(60, TimeUnit.SECONDS), "close() did not end:\n${output.readText()}")
                } finally {
                    process.destroyForcibly()
                }
                val text = output.readText()
                assertTrue("PROBE-END" in text, "the probe did not reach its end:\n${text.takeLast(4000)}")
                assertFalse("Internal client has been dropped" in text, "closing wrote an error:\n${text.takeLast(4000)}")
                val millis = Regex("PROBE-CLOSED (\\d+)").find(text)!!.groupValues[1].toLong()
                assertTrue(millis < 4_000, "close() took $millis ms")
            } finally {
                output.delete()
            }
        }
    }

    private fun probe(
        main: String,
        output: File,
        vararg args: String,
    ): Process =
        ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path,
            "-cp",
            System.getProperty("java.class.path"),
            main,
            *args,
        ).redirectErrorStream(true).redirectOutput(output).start()

    private fun closesQuietly(
        port: Int,
        cluster: Boolean,
        vararg credentials: String,
    ) {
        val text = closes(port, cluster, *credentials)
        assertFalse("ERROR" in text, "closing wrote an error:\n${text.takeLast(4000)}")
        assertFalse("Failed to subscribe" in text, "closing wrote a subscription failure:\n${text.takeLast(4000)}")
    }

    /** What [TieredCloseProbe] wrote. */
    private fun closes(
        port: Int,
        cluster: Boolean,
        vararg credentials: String,
    ): String {
        val output = File.createTempFile("smartcache-close", ".log")
        try {
            val process = probe(TieredCloseProbe::class.java.name, output, "$port", "$cluster", *credentials)
            val finished = process.waitFor(120, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            val text = output.readText()
            assertTrue(finished, "the probe JVM did not finish:\n${text.takeLast(2000)}")
            assertEquals(0, process.exitValue(), "the probe JVM failed:\n${text.takeLast(2000)}")
            assertTrue("PROBE-END" in text, "the probe did not reach its end:\n${text.takeLast(2000)}")
            println(text.lineSequence().filter { "PROBE-MILLIS" in it }.joinToString())
            return text
        } finally {
            output.delete()
        }
    }
}
