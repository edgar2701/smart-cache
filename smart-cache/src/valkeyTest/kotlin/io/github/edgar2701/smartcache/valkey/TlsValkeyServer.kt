// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/**
 * A Valkey that only listens with TLS, standalone or a cluster of three primaries in one container, with the
 * certificates of [certificates] copied into its volume. It starts asking for no client certificate;
 * [requireClientCertificate] changes that while it runs.
 */
internal class TlsValkeyServer private constructor(
    val certificates: Certificates,
    val cluster: Boolean,
) : AutoCloseable {
    private val volume = Docker.createVolume()
    private var container: String? = null
    private var ports: List<Int> = emptyList()

    /** The port of the server, or of the first node of the cluster. */
    val port: Int get() = ports.first()

    private fun copyCertificates() {
        val staging = Files.createTempDirectory("smartcache-tls").toFile()
        try {
            val tls = File(staging, "tls").apply { check(mkdir()) }
            mapOf(
                "ca.crt" to certificates.ca,
                "server.crt" to certificates.server.certificate,
                "server.key" to certificates.server.key,
                "client.crt" to certificates.client.certificate,
                "client.key" to certificates.client.key,
            ).forEach { (name, content) ->
                // Readable by the user `valkey` of the container; the directory of the machine is private.
                File(tls, name).apply { writeBytes(content) }.setReadable(true, false)
            }
            tls.setReadable(true, false)
            tls.setExecutable(true, false)
            Docker.copyIntoVolume(volume, tls)
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun serverOptions(port: String): List<String> =
        listOf(
            "--port",
            "0",
            "--tls-port",
            port,
            "--tls-cert-file",
            "/data/tls/server.crt",
            "--tls-key-file",
            "/data/tls/server.key",
            "--tls-ca-cert-file",
            "/data/tls/ca.crt",
            "--tls-auth-clients",
            "no",
            "--protected-mode",
            "no",
        )

    private fun clusterScript(ports: List<Int>): String =
        """
        set -e
        for p in ${ports.joinToString(" ")}; do
          mkdir -p /data/${'$'}p
          valkey-server ${serverOptions("\$p").joinToString(" ")} --dir /data/${'$'}p --cluster-enabled yes \
            --tls-cluster yes --cluster-config-file nodes.conf --cluster-announce-ip 127.0.0.1 --daemonize yes \
            --logfile /data/${'$'}p/valkey.log
        done
        for p in ${ports.joinToString(" ")}; do
          until [ "${'$'}(valkey-cli $CLI_TLS -p ${'$'}p ping 2>/dev/null)" = "PONG" ]; do sleep 0.1; done
        done
        valkey-cli $CLI_TLS --cluster create ${ports.joinToString(" ") { "127.0.0.1:$it" }} --cluster-yes
        exec tail -f /dev/null
        """.trimIndent()

    private fun launch() {
        copyCertificates()
        val started =
            Docker.startContainerOnFreePorts(
                if (cluster) "tls-cluster" else "tls",
                volume,
                nextPorts = { if (cluster) ClusterValkey.freeClusterPorts() else listOf(Docker.freePort()) },
                spec = { chosen ->
                    if (cluster) {
                        "sh" to listOf("-c", clusterScript(chosen))
                    } else {
                        null to listOf("valkey-server") + serverOptions("${chosen.single()}") + listOf("--dir", "/data")
                    }
                },
            )
        container = started.first
        ports = started.second
        awaitReady()
    }

    private fun awaitReady() {
        for (node in ports) {
            awaitCondition("the TLS server on port $node is ready", timeout = 90.seconds) {
                if (cluster) {
                    val info = cliOnNode(node, "cluster", "info")
                    "cluster_state:ok" in info && "cluster_slots_assigned:16384" in info
                } else {
                    cliOnNode(node, "PING") == "PONG"
                }
            }
        }
    }

    private fun cliOnNode(
        port: Int,
        vararg command: String,
    ): String =
        Docker.runOk(
            "exec",
            checkNotNull(container),
            "valkey-cli",
            *CLI_TLS.split(" ").toTypedArray(),
            "-p",
            "$port",
            *command,
            timeout = 30.seconds,
        )

    /** The value of [key], followed through `MOVED` in a cluster. */
    fun value(key: String): String = if (cluster) cliOnNode(port, "-c", "GET", key) else cliOnNode(port, "GET", key)

    /** `tls-auth-clients` on every node: whether a client without a certificate of the CA is refused. */
    fun requireClientCertificate(required: Boolean) {
        for (node in ports) {
            val reply = cliOnNode(node, "CONFIG", "SET", "tls-auth-clients", if (required) "yes" else "no")
            check(reply == "OK") { "CONFIG SET tls-auth-clients failed: $reply" }
        }
    }

    /** Stops the container (standalone) and returns once its port refuses connections. */
    fun stop() {
        Docker.stopContainer(checkNotNull(container))
        awaitPortsRefused(ports)
    }

    /** Starts the stopped container again, on the same port; its options are those of the start. */
    fun startAgain() {
        Docker.startAgainOnSamePort(checkNotNull(container))
        awaitReady()
    }

    override fun close() {
        Docker.remove(listOfNotNull(container), listOf(volume))
    }

    companion object {
        /** `valkey-cli` presents the client certificate always: a server that does not ask for it ignores it. */
        private const val CLI_TLS =
            "--tls --cacert /data/tls/ca.crt --cert /data/tls/client.crt --key /data/tls/client.key"

        fun start(cluster: Boolean): TlsValkeyServer {
            Docker.requireAvailable()
            val server = TlsValkeyServer(Certificates.generate(), cluster)
            try {
                server.launch()
            } catch (failure: Throwable) {
                server.close()
                throw failure
            }
            return server
        }
    }
}
