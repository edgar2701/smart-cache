// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import glide.api.GlideClient
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.GlideConnection
import io.github.edgar2701.smartcache.internal.GlideInvalidationBus
import io.github.edgar2701.smartcache.internal.GlideL2Store
import io.github.edgar2701.smartcache.internal.SeedCheck
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

/**
 * What the child JVM of [TieredCloseLogsTest] runs for a `SUBSCRIBE` that is still in flight when the instance closes, as
 * the one of the probe of the outage mode can be: subscribe without waiting for it, and close at once.
 */
internal object SubscribeInFlightCloseProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val config =
            ValkeyConfig
                .host("127.0.0.1")
                .withPort(args[0].toInt())
                .withTls(false)
        repeat(24) { round ->
            val receiver = GlideInvalidationBus.Receiver(System.getLogger("probe"))
            val client = GlideL2Store.connectClient(config, GlideL2Store.CONNECT_TIMEOUT, receiver)
            val connection = GlideConnection(config, receiver, SeedCheck.of(config), client)
            val bus = GlideInvalidationBus(connection, "app:inv")
            runBlocking {
                // Without a connection yet; with one; and with a Valkey that holds the commands for a while, less and
                // more than close() waits.
                if (round % 4 != 0) connection.ping()
                if (round % 4 >= 2) {
                    val millis = if (round % 4 == 2) "200" else "900"
                    connection.call { (it as GlideClient).customCommand(arrayOf("CLIENT", "PAUSE", millis, "ALL")) }
                }
                val subscribing = launch(start = CoroutineStart.UNDISPATCHED) { runCatching { bus.subscribe() } }
                delay((round / 4).toLong()) // different moments of the request
                subscribing.cancel() // as close() cancels the probe before it closes the bus
                bus.close()
                connection.close()
            }
        }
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

            assertFalse(password in text, "the output holds the password")
            val errors = text.lineSequence().filter { "ERROR" in it }.toList()
            assertEquals(3, errors.size, "one line for each of the three closes:\n${text.takeLast(4000)}")
            assertTrue(errors.all { "Failed to unsubscribe" in it }, text.takeLast(4000))
        }
    }

    @Test
    fun `an unsubscription that Valkey does not confirm in time is left in a DEBUG line`() {
        StandaloneValkey.start().use { valkey ->
            val password = valkey.createUser()
            val logger = LinesLogger()
            val config = valkey.config().withCredentials("app", password)
            val connection = GlideInvalidationBus.connect(config, "app:inv", logger)
            try {
                runBlocking { connection.bus.close() }
            } finally {
                runBlocking { connection.store.close() }
            }

            val line = logger.lines.single { it.startsWith("DEBUG") }
            assertTrue("did not confirm the unsubscription" in line, line)
            assertFalse(password in line || "app:inv" in line, "the line holds a secret or a name: $line")
        }
    }

    /** An ACL user for `tiered` with the prefix `app`: what the library needs, plus [extra]; returns its password. */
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

    @Test
    fun `closing while a SUBSCRIBE is in flight writes no error`() {
        StandaloneValkey.start().use { valkey ->
            val text = run(SubscribeInFlightCloseProbe::class.java.name, "${valkey.port}")
            assertFalse("ERROR" in text, "closing wrote an error:\n${text.takeLast(4000)}")
        }
    }

    @Test
    fun `closing an instance that started in outage mode writes no error`() {
        closesAfterStartingDown(recover = false)
    }

    @Test
    fun `closing an instance that started in outage mode and recovered writes no error`() {
        closesAfterStartingDown(recover = true)
    }

    private fun closesAfterStartingDown(recover: Boolean) {
        StandaloneValkey.start().use { valkey ->
            valkey.pause()
            val output = File.createTempFile("smartcache-close", ".log")
            try {
                val process = probe(TieredCloseWithoutValkeyProbe::class.java.name, output, "${valkey.port}", "false")
                try {
                    awaitCondition("the probe to be ready:\n${output.readText()}") { "PROBE-READY" in output.readText() }
                    if (recover) {
                        valkey.unpause()
                        // The probe of the outage mode runs every 5 s, and subscribes before it ends the outage.
                        awaitCondition("the subscription of the recovery") { valkey.cli("PUBSUB", "CHANNELS").contains("app:inv") }
                    }
                    process.outputStream.bufferedWriter().use { it.write("go\n") }
                    assertTrue(process.waitFor(60, TimeUnit.SECONDS), "close() did not end:\n${output.readText()}")
                } finally {
                    process.destroyForcibly()
                }
                val text = output.readText()
                assertTrue("PROBE-END" in text, "the probe did not reach its end:\n${text.takeLast(4000)}")
                assertTrue("starting in outage mode" in text, "it did not start in outage mode:\n${text.takeLast(4000)}")
                assertFalse("ERROR" in text, "closing wrote an error:\n${text.takeLast(4000)}")
            } finally {
                output.delete()
            }
        }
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
        val text = run(TieredCloseProbe::class.java.name, "$port", "$cluster", *credentials)
        println(text.lineSequence().filter { "PROBE-MILLIS" in it }.joinToString())
        return text
    }

    /** What the child JVM of [main] wrote, checked to have ended well. */
    private fun run(
        main: String,
        vararg args: String,
    ): String {
        val output = File.createTempFile("smartcache-close", ".log")
        try {
            val process = probe(main, output, *args)
            val finished = process.waitFor(120, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            val text = output.readText()
            assertTrue(finished, "the probe JVM did not finish:\n${text.takeLast(2000)}")
            assertEquals(0, process.exitValue(), "the probe JVM failed:\n${text.takeLast(2000)}")
            assertTrue("PROBE-END" in text, "the probe did not reach its end:\n${text.takeLast(2000)}")
            return text
        } finally {
            output.delete()
        }
    }
}
