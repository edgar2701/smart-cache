// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The Docker helper itself (brief, `valkeyTest`): a server stops and starts again with the same data, on the same
 * port or on another free one (task 6.1 needs it), and every container and volume of the run is removed.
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
}
