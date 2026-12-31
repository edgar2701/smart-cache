// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The Docker helper itself: a server stops and starts again with the same data, on the same
 * port or on another free one (the outage tests need it), and every container and volume of the run is removed.
 */
class DockerHelperTest {
    @Test
    fun `a restart on the same port keeps the data`() {
        StandaloneValkey.start().use { valkey ->
            valkey.cli("SET", "kept", "yes")
            val before = valkey.port

            valkey.restart()

            assertEquals(before, valkey.port)
            assertEquals("yes", valkey.cli("GET", "kept"))
        }
    }

    @Test
    fun `a restart on another free port keeps the data`() {
        StandaloneValkey.start().use { valkey ->
            valkey.cli("SET", "kept", "yes")
            val before = valkey.port

            valkey.restartOnAnotherPort()

            assertNotEquals(before, valkey.port)
            assertEquals("yes", valkey.cli("GET", "kept"))
        }
    }

    @Test
    fun `a restart on another port moves on when docker reports the first candidate in use`() {
        val volume = Docker.createVolume()
        val taken = Docker.freePort()
        // Docker itself holds the port, through a container of this run.
        val blocker = Docker.startContainer("blocker", volume, listOf(taken), entrypoint = "sleep", args = listOf("infinity"))
        try {
            StandaloneValkey.start().use { valkey ->
                valkey.cli("SET", "kept", "yes")
                val before = valkey.port
                val offered = mutableListOf<Int>()

                valkey.restartOnAnotherPort { (if (offered.isEmpty()) taken else Docker.freePort()).also { offered += it } }

                assertEquals(taken, offered.first())
                assertNotEquals(taken, valkey.port)
                assertNotEquals(before, valkey.port)
                assertEquals("yes", valkey.cli("GET", "kept"))
            }
        } finally {
            Docker.remove(listOf(blocker), listOf(volume))
        }
    }

    @Test
    fun `the data is published on the loopback of the machine only`() {
        StandaloneValkey.start().use { valkey ->
            val published = Docker.runOk("ps", "--filter", "label=${Docker.LABEL_KEY}=${Docker.runId}", "--format", "{{.Ports}}")

            assertTrue(published.contains("127.0.0.1:${valkey.port}->${valkey.port}/tcp"), published)
            // The image also lists its own 6379/tcp, which is not published: only the entries with `->` are.
            val bindings = published.split(",").map { it.trim() }.filter { "->" in it }
            assertTrue(bindings.isNotEmpty() && bindings.all { it.startsWith("127.0.0.1:") }, published)
        }
    }

    @Test
    fun `closing removes the containers and the volume of the server and nothing else`() {
        val keeper = StandaloneValkey.start()
        try {
            val doomed = StandaloneValkey.start()
            val before = Docker.containersOfThisRun().size
            val volumesBefore = Docker.volumesOfThisRun().size

            doomed.close()

            assertEquals(before - 1, Docker.containersOfThisRun().size)
            assertEquals(volumesBefore - 1, Docker.volumesOfThisRun().size)
            assertEquals("PONG", keeper.cli("PING"), "the other server was not touched")
        } finally {
            keeper.close()
        }
    }

    @Test
    fun `a cluster of three primaries answers on the same ports it announces`() {
        ClusterValkey.start().use { cluster ->
            val nodes = cluster.cli("cluster", "nodes")

            assertEquals(3, nodes.lines().count { "master" in it }, nodes)
            assertTrue(nodes.lines().all { "127.0.0.1:" in it }, nodes)
        }
    }

    @Test
    fun `the ports of a cluster are never 10000 apart, which is the bus port of the other node`() {
        val candidates = listOf(30_000, 40_000, 30_000, 20_000, 25_000, 26_000).iterator()

        assertEquals(listOf(30_000, 25_000, 26_000), ClusterValkey.freeClusterPorts(candidates::next))
    }

    @Test
    fun `waiting with no time left still checks the condition once`() {
        // Callers pass what is left of a bound, which can be zero or negative.
        for (timeout in listOf(Duration.ZERO, (-1).seconds)) {
            awaitCondition("a condition that holds", timeout) { true }
            assertThrows<AssertionError> { awaitCondition("a condition that does not hold", timeout) { false } }
        }
    }

    @Test
    fun `waiting for refused ports fails, naming the port, while one of them is still listening`() {
        val closed = Docker.freePort()
        listener().use { server ->
            val acceptor = acceptAndCut(server)

            val failure = assertThrows<AssertionError> { awaitPortsRefused(listOf(closed, server.localPort), timeout = 500.milliseconds) }

            assertTrue("port ${server.localPort}" in failure.message.orEmpty(), failure.message)
            server.close()
            acceptor.join(5_000)
        }
    }

    @Test
    fun `waiting for refused ports returns once a port that accepted and cut its connections stops listening`() {
        listener().use { server ->
            val accepted = AtomicInteger()
            // As Docker after a stop: the port still takes a few connections and cuts them, and then it is closed.
            val acceptor = acceptAndCut(server, accepted, closeAfter = 3)

            awaitPortsRefused(listOf(server.localPort))

            assertEquals(3, accepted.get(), "it waited while the port was accepting")
            assertTrue(server.isClosed)
            acceptor.join(5_000)
        }
    }

    @Test
    fun `one accepted connection starts the series of refusals again`() {
        val answers = ArrayDeque(listOf(true, true, true, true, false))
        val probes = AtomicInteger()

        awaitPortsRefused(listOf(1)) {
            probes.incrementAndGet()
            answers.removeFirstOrNull() ?: true
        }

        // Four refusals, an accepted connection, and then five refusals in a row.
        assertEquals(10, probes.get())
    }

    private fun listener(): ServerSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    /** Accepts and closes each connection to [server], and closes [server] itself after [closeAfter] of them. */
    private fun acceptAndCut(
        server: ServerSocket,
        accepted: AtomicInteger = AtomicInteger(),
        closeAfter: Int = Int.MAX_VALUE,
    ): Thread =
        thread {
            // accept() throws once the server is closed, which ends the thread.
            runCatching {
                while (accepted.get() < closeAfter) {
                    server.accept().close()
                    if (accepted.incrementAndGet() == closeAfter) server.close()
                }
            }
        }
}
