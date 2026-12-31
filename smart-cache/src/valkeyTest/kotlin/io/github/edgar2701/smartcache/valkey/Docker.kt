// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.ValkeyConfig
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The `docker` command, called through [ProcessBuilder] (no library). Everything this run creates carries the label
 * [LABEL_KEY]=[runId]; [removeEverything] removes exactly that, also from a shutdown hook, and never touches any other
 * container, image or volume.
 */
internal object Docker {
    /**
     * Official image `valkey/valkey` 9.2.1 by the digest of its multi-arch index (arm64 and amd64), so that a laptop and
     * a CI runner run the same bytes. Obtained from the Docker Hub registry: the `docker-content-digest` header of
     * `GET /v2/valkey/valkey/manifests/9.2.1` with an OCI index `Accept`.
     */
    const val IMAGE = "valkey/valkey:9.2.1@sha256:1b0f8bddc9e92cfb06880738844dcfab84133c7b6a4825f5379cfcd7b8d53c70"

    /** The label key of the containers and volumes of this project's tests. Its value is the id of one test run. */
    const val LABEL_KEY = "io.github.edgar2701.smartcache.valkeytest"

    val runId: String = UUID.randomUUID().toString()

    private val counter =
        java.util.concurrent.atomic
            .AtomicInteger()
    private val ownContainers = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val ownVolumes = java.util.concurrent.CopyOnWriteArrayList<String>()

    init {
        Runtime.getRuntime().addShutdownHook(Thread({ runCatching { removeEverything() } }, "valkeytest-cleanup"))
    }

    class Result(
        val exitCode: Int,
        val output: String,
    )

    /** Runs `docker [args]` and waits at most [timeout]. */
    fun run(
        vararg args: String,
        timeout: Duration = 120.seconds,
    ): Result {
        val process =
            try {
                ProcessBuilder(listOf("docker") + args).redirectErrorStream(true).start()
            } catch (failure: java.io.IOException) {
                throw AssertionError("The docker command cannot be run, and valkeyTest needs Docker: ${failure.message}", failure)
            }
        val output = StringBuilder()
        val reader = Thread { process.inputStream.bufferedReader().forEachLine { output.appendLine(it) } }.apply { start() }
        if (!process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            throw AssertionError("`docker ${args.take(2).joinToString(" ")}` did not finish within $timeout")
        }
        reader.join()
        return Result(process.exitValue(), output.toString().trim())
    }

    /** Like [run], but a non-zero exit fails with the output of docker. */
    fun runOk(
        vararg args: String,
        timeout: Duration = 120.seconds,
    ): String {
        val result = run(*args, timeout = timeout)
        check(result.exitCode == 0) { "`docker ${args.joinToString(" ")}` failed (${result.exitCode}): ${result.output}" }
        return result.output
    }

    /** Fails with a clear message when the Docker daemon does not answer. */
    fun requireAvailable() {
        val result = run("version", "--format", "{{.Server.Version}}", timeout = 30.seconds)
        if (result.exitCode != 0) throw AssertionError("Docker is not available, and valkeyTest needs it: ${result.output}")
    }

    fun newName(kind: String): String = "smartcache-valkeytest-${runId.take(8)}-$kind-${counter.incrementAndGet()}"

    /** Creates a labeled volume that holds the data of one server, so that a restart can find it again. */
    fun createVolume(): String {
        val name = newName("data")
        runOk("volume", "create", "--label", "$LABEL_KEY=$runId", name)
        ownVolumes += name
        return name
    }

    /**
     * Starts a labeled container in the background and returns its name. [args] go after the image (or [entrypoint]).
     * A single attempt: a busy port fails with the output of docker. See [startContainerOnFreePorts] to retry.
     */
    fun startContainer(
        kind: String,
        volume: String,
        ports: List<Int>,
        entrypoint: String? = null,
        args: List<String>,
    ): String {
        val name = newName(kind)
        ownContainers += name
        runOk(*runCommand(name, volume, ports, entrypoint, args), timeout = 300.seconds)
        return name
    }

    private fun runCommand(
        name: String,
        volume: String,
        ports: List<Int>,
        entrypoint: String?,
        args: List<String>,
    ): Array<String> =
        buildList {
            addAll(listOf("run", "-d", "--init", "--name", name, "--label", "$LABEL_KEY=$runId", "-v", "$volume:/data"))
            // Published on the loopback of the machine only, with the same port inside and outside.
            ports.forEach { addAll(listOf("-p", "127.0.0.1:$it:$it")) }
            if (entrypoint != null) addAll(listOf("--entrypoint", entrypoint))
            add(IMAGE)
            addAll(args)
        }.toTypedArray()

    /** Attempts of [startContainerOnFreePorts] and [startAgainOnSamePort] before they give up. */
    private const val PORT_ATTEMPTS = 5

    /**
     * Whether `docker run` or `docker start` failed because a host port is taken: exit status 125 (the daemon refused) with
     * the text of the daemon in the output. The free port that a test picks can be taken by someone else before docker binds it.
     */
    private fun isPortInUse(result: Result): Boolean =
        result.exitCode == 125 && ("address already in use" in result.output || "port is already allocated" in result.output)

    /**
     * Starts a container whose ports come from [nextPorts] and whose command depends on them ([spec] gives the entrypoint
     * and the arguments for a list of ports). If docker fails because a port is in use, it removes the half-created
     * container and tries again with new ports, up to [PORT_ATTEMPTS] attempts in all. Any other failure is raised at once.
     * Returns the name and the ports it ended up with.
     */
    fun startContainerOnFreePorts(
        kind: String,
        volume: String,
        nextPorts: () -> List<Int>,
        spec: (List<Int>) -> Pair<String?, List<String>>,
    ): Pair<String, List<Int>> {
        var last = ""
        repeat(PORT_ATTEMPTS) {
            val ports = nextPorts()
            val name = newName(kind)
            ownContainers += name
            val (entrypoint, args) = spec(ports)
            val result = run(*runCommand(name, volume, ports, entrypoint, args), timeout = 300.seconds)
            if (result.exitCode == 0) return name to ports
            last = result.output
            remove(listOf(name), emptyList())
            check(isPortInUse(result)) { "`docker run` failed (${result.exitCode}): ${result.output}" }
        }
        throw AssertionError("A free port was taken by someone else in each of $PORT_ATTEMPTS attempts. Last error: $last")
    }

    /**
     * Like [startContainer] for a port that the caller chose and that must not change: if it is in use, waits a second and
     * tries again, up to [PORT_ATTEMPTS] attempts in all (the old container may still be releasing it).
     */
    fun startContainerOnSamePort(
        kind: String,
        volume: String,
        ports: List<Int>,
        entrypoint: String? = null,
        args: List<String>,
    ): String {
        var last = ""
        repeat(PORT_ATTEMPTS) {
            val name = newName(kind)
            ownContainers += name
            val result = run(*runCommand(name, volume, ports, entrypoint, args), timeout = 300.seconds)
            if (result.exitCode == 0) return name
            last = result.output
            remove(listOf(name), emptyList())
            check(isPortInUse(result)) { "`docker run` failed (${result.exitCode}): ${result.output}" }
            Thread.sleep(1_000)
        }
        throw AssertionError("The port $ports stayed in use in each of $PORT_ATTEMPTS attempts. Last error: $last")
    }

    /** `docker start` of a stopped container that must keep its ports; a port in use is retried a bounded number of times. */
    fun startAgainOnSamePort(container: String) {
        var last = ""
        repeat(PORT_ATTEMPTS) {
            val result = run("start", container, timeout = 120.seconds)
            if (result.exitCode == 0) return
            last = result.output
            check(isPortInUse(result)) { "`docker start $container` failed (${result.exitCode}): ${result.output}" }
            Thread.sleep(1_000)
        }
        throw AssertionError("The ports of $container stayed in use in each of $PORT_ATTEMPTS attempts. Last error: $last")
    }

    /**
     * Copies the directory [directory] of this machine into `/data` of [volume], through a container that is created and
     * never started: the daemon may not share any directory of the machine, so there is no bind mount. The files get
     * `root` as owner and keep their permissions.
     */
    fun copyIntoVolume(
        volume: String,
        directory: java.io.File,
    ) {
        val name = newName("copy")
        ownContainers += name
        runOk("create", "--name", name, "--label", "$LABEL_KEY=$runId", "-v", "$volume:/data", IMAGE, timeout = 300.seconds)
        try {
            runOk("cp", directory.path, "$name:/data/")
        } finally {
            remove(listOf(name), emptyList())
        }
    }

    fun stopContainer(name: String) {
        runOk("stop", "-t", "30", name, timeout = 60.seconds)
    }

    /** Removes the given containers (running or not) and then the given volumes. Safe to call twice. */
    fun remove(
        containers: List<String>,
        volumes: List<String>,
    ) {
        if (containers.isNotEmpty()) run("rm", "-f", *containers.toTypedArray(), timeout = 60.seconds)
        if (volumes.isNotEmpty()) run("volume", "rm", "-f", *volumes.toTypedArray(), timeout = 60.seconds)
        ownContainers.removeAll(containers)
        ownVolumes.removeAll(volumes)
    }

    /** Removes everything this run created, by label. Only the shutdown hook uses it: a leak guard. */
    fun removeEverything() {
        val containers = run("ps", "-a", "-q", "--filter", "label=$LABEL_KEY=$runId").output.lines().filter { it.isNotBlank() }
        if (containers.isNotEmpty()) run("rm", "-f", *containers.toTypedArray(), timeout = 60.seconds)
        val volumes = run("volume", "ls", "-q", "--filter", "label=$LABEL_KEY=$runId").output.lines().filter { it.isNotBlank() }
        if (volumes.isNotEmpty()) run("volume", "rm", "-f", *volumes.toTypedArray(), timeout = 60.seconds)
        ownContainers.clear()
        ownVolumes.clear()
    }

    /** Containers of this run that still exist, running or not. */
    fun containersOfThisRun(): List<String> =
        run("ps", "-a", "--filter", "label=$LABEL_KEY=$runId", "--format", "{{.Names}}").output.lines().filter { it.isNotBlank() }

    fun volumesOfThisRun(): List<String> =
        run("volume", "ls", "--filter", "label=$LABEL_KEY=$runId", "--format", "{{.Name}}").output.lines().filter { it.isNotBlank() }

    /** A port that is free on the loopback now. */
    fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    /** A free port below 50000, so that the cluster bus port (port + 10000) is valid too. */
    fun freeClusterPort(): Int {
        repeat(200) {
            val candidate = Random.nextInt(20_000, 50_000)
            val free = runCatching { ServerSocket(candidate, 1, InetAddress.getByName("127.0.0.1")).use { true } }.getOrDefault(false)
            if (free) return candidate
        }
        throw AssertionError("no free port found for the cluster")
    }
}

/**
 * Waits for [condition] with bounded polls; fails with [message] if it does not hold within [timeout]. Never a fixed
 * pause. The condition is checked at least once, also with a [timeout] of zero or less.
 */
internal fun awaitCondition(
    message: String,
    timeout: Duration = 30.seconds,
    condition: () -> Boolean,
) {
    val deadline = System.nanoTime() + timeout.inWholeNanoseconds
    var lastError: Throwable? = null
    do {
        try {
            if (condition()) return
            lastError = null
        } catch (failure: Exception) {
            lastError = failure
        }
        Thread.sleep(25)
    } while (System.nanoTime() < deadline)
    throw AssertionError(
        "Timed out after $timeout waiting for: $message" + (
            lastError?.let {
                " (last error: ${it.javaClass.simpleName})"
            } ?: ""
        ),
    )
}

/**
 * Waits until each of [ports] on the loopback refuses connections, [REFUSALS_IN_A_ROW] times in a row across polls.
 *
 * `docker stop` returns before the published ports are closed: Docker Desktop can go on accepting TCP on them for a few
 * seconds, and then cuts the connection, which a client takes for a server that answers.
 */
internal fun awaitPortsRefused(
    ports: List<Int>,
    timeout: Duration = 30.seconds,
    refused: (Int) -> Boolean = ::refusesConnection,
) {
    for (port in ports) {
        var inARow = 0
        awaitCondition("port $port on 127.0.0.1 refuses connections", timeout) {
            inARow = if (refused(port)) inARow + 1 else 0
            inARow >= REFUSALS_IN_A_ROW
        }
    }
}

private const val REFUSALS_IN_A_ROW = 5

/** Only a refusal counts: an accepted connection, a timeout or any other failure does not. */
private fun refusesConnection(port: Int): Boolean =
    try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 1_000) }
        false
    } catch (refusal: ConnectException) {
        true
    } catch (other: IOException) {
        false
    }

/** A Valkey that tests can reach on `127.0.0.1`. */
internal interface ValkeyFixture : AutoCloseable {
    /** A configuration for a client of this server (TLS off: the server speaks plain text, published on loopback only). */
    fun config(
        password: String? = null,
        requestTimeout: java.time.Duration = java.time.Duration.ofSeconds(5),
    ): ValkeyConfig

    /** Runs a command with `valkey-cli` on the server (on the first node of a cluster). */
    fun cli(vararg command: String): String

    /** Runs a command with `valkey-cli` on every node (one for a standalone server); one output per node. */
    fun cliOnEveryNode(vararg command: String): List<String>
}

/**
 * One standalone server in a container, with `appendonly yes` on a labeled volume, so that it can be stopped and started
 * again with the same data, on the same port ([restart]) or on another one ([restartOnAnotherPort]).
 */
internal class StandaloneValkey private constructor(
    private val password: String?,
    requestedPort: Int?,
) : ValkeyFixture {
    private val volume = Docker.createVolume()
    private val containers = mutableListOf<String>()
    private var container: String
    var port: Int = requestedPort ?: Docker.freePort()
        private set

    init {
        container =
            try {
                // A port the caller did not ask for may change if someone takes it before docker binds it.
                var first = true
                startServer(requestedPort) { (if (first) port else Docker.freePort()).also { first = false } }
            } catch (failure: Throwable) {
                // Nobody gets this object, so nobody would close it: remove what was started.
                close()
                throw failure
            }
    }

    /**
     * Starts the server on [fixedPort], or, without one, on a port from [candidates], asking for another if docker reports
     * it in use. [port] is the final one.
     */
    private fun startServer(
        fixedPort: Int?,
        candidates: () -> Int = { port },
    ): String {
        fun spec(port: Int): Pair<String?, List<String>> =
            null to
                buildList {
                    addAll(listOf("valkey-server", "--port", "$port", "--dir", "/data", "--appendonly", "yes", "--appendfsync", "always"))
                    // The published port reaches the server from the Docker bridge, which protected mode would refuse.
                    addAll(listOf("--protected-mode", "no"))
                    if (password != null) addAll(listOf("--requirepass", password))
                }
        val name: String
        if (fixedPort != null) {
            port = fixedPort
            name = Docker.startContainerOnSamePort("standalone", volume, listOf(port), args = spec(port).second)
        } else {
            val started =
                Docker.startContainerOnFreePorts(
                    "standalone",
                    volume,
                    nextPorts = { listOf(candidates()) },
                    spec = { ports -> spec(ports.single()) },
                )
            name = started.first
            port = started.second.single()
        }
        containers += name
        awaitCondition("the server on port $port answers PING") { cli(name, port, "PING") == "PONG" }
        return name
    }

    private fun cli(
        name: String,
        port: Int,
        vararg command: String,
    ): String {
        val auth = if (password != null) arrayOf("--no-auth-warning", "-a", password) else emptyArray()
        val result = Docker.run("exec", name, "valkey-cli", "-p", "$port", *auth, *command, timeout = 30.seconds)
        check(result.exitCode == 0) { "valkey-cli failed: ${result.output}" }
        return result.output
    }

    /** Runs a command with `valkey-cli` inside the container, for example `cli("GET", "k")`. */
    override fun cli(vararg command: String): String = cli(container, port, *command)

    override fun cliOnEveryNode(vararg command: String): List<String> = listOf(cli(*command))

    override fun config(
        password: String?,
        requestTimeout: java.time.Duration,
    ): ValkeyConfig {
        val config =
            ValkeyConfig
                .host("127.0.0.1")
                .withPort(port)
                .withTls(false)
                .withRequestTimeout(requestTimeout)
        return (password ?: this.password)?.let { config.withPassword(it) } ?: config
    }

    /** Stops the server (a clean shutdown that keeps the data) and returns once its port refuses connections. */
    fun stop() {
        Docker.stopContainer(container)
        awaitPortsRefused(listOf(port))
    }

    /** Freezes the server: its connections stay open and nothing is answered, until [unpause]. */
    fun pause() {
        Docker.runOk("pause", container, timeout = 30.seconds)
    }

    fun unpause() {
        Docker.runOk("unpause", container, timeout = 30.seconds)
    }

    /**
     * Makes the server a replica of a primary that does not exist (nothing listens on port 1 of the container): it keeps
     * its data, goes on serving reads (`replica-serve-stale-data` is `yes` by default, so there is no `MASTERDOWN`) and
     * refuses writes with `READONLY`, as an old primary does after a failover. A real second server would replace the
     * data with its own at the first synchronization, and the old values that a test looks for would be gone.
     */
    fun becomeReplica() {
        check(cli("REPLICAOF", "127.0.0.1", "1") == "OK") { "REPLICAOF failed" }
    }

    /** Makes the server a primary again, with the data it kept. */
    fun becomePrimary() {
        check(cli("REPLICAOF", "NO", "ONE") == "OK") { "REPLICAOF NO ONE failed" }
    }

    /** Stops the server if it runs and starts it again with the same data, on [onPort] (the same one by default). */
    fun restart(onPort: Int = port) {
        replaceServer { startServer(onPort) }
    }

    private fun replaceServer(start: () -> String) {
        stop()
        // A new container on the same volume: the data (the append-only file) is the same, the port can change.
        Docker.remove(listOf(container), emptyList())
        containers -= container
        container = start()
    }

    /** Restarts on a port other than the current one, taken from [candidates]. */
    fun restartOnAnotherPort(candidates: () -> Int = Docker::freePort) {
        val previous = port
        replaceServer { startServer(fixedPort = null) { generateSequence(candidates).first { it != previous } } }
    }

    override fun close() {
        Docker.remove(containers.toList(), listOf(volume))
    }

    companion object {
        fun start(
            password: String? = null,
            port: Int? = null,
        ): StandaloneValkey {
            Docker.requireAvailable()
            return StandaloneValkey(password, port)
        }
    }
}

/**
 * A cluster of three primaries in ONE container; each node uses the same port inside and outside. With [replicas], each
 * primary also has one replica, six nodes in all, and [nodeTimeout] is their `cluster-node-timeout`.
 */
internal class ClusterValkey private constructor(
    private val replicas: Boolean = false,
    private val nodeTimeout: Duration? = null,
) : ValkeyFixture {
    private val volume = Docker.createVolume()
    private val nodeCount = if (replicas) 6 else 3
    private var ports = freeClusterPorts(count = nodeCount)
    private lateinit var container: String

    init {
        try {
            launch()
        } catch (failure: Throwable) {
            Docker.remove(listOfNotNull(if (::container.isInitialized) container else null), listOf(volume))
            throw failure
        }
    }

    private fun launch() {
        var first = true
        val started =
            Docker.startContainerOnFreePorts(
                "cluster",
                volume,
                nextPorts = { (if (first) ports else freeClusterPorts(count = nodeCount)).also { first = false } },
                spec = { chosen -> "sh" to listOf("-c", script(chosen)) },
            )
        container = started.first
        ports = started.second
        awaitHealthy()
    }

    private fun script(ports: List<Int>): String =
        """
        set -e
        for p in ${ports.joinToString(" ")}; do
          mkdir -p /data/${'$'}p
          ${nodeCommand("${'$'}p")}
        done
        for p in ${ports.joinToString(" ")}; do
          until [ "${'$'}(valkey-cli -p ${'$'}p ping 2>/dev/null)" = "PONG" ]; do sleep 0.1; done
        done
        # Only the first start creates the cluster; a restart finds it again in nodes.conf, on the same volume.
        if [ ! -f /data/cluster-created ]; then
          valkey-cli --cluster create ${ports.joinToString(
            " ",
        ) { "127.0.0.1:$it" }} --cluster-yes${if (replicas) " --cluster-replicas 1" else ""}
          touch /data/cluster-created
        fi
        exec tail -f /dev/null
        """.trimIndent()

    private fun awaitHealthy() {
        try {
            awaitNodes()
        } catch (failure: AssertionError) {
            throw AssertionError("${failure.message}\nPorts: $ports\n${startLogs()}", failure)
        }
    }

    /** The output of the start script and the end of the log of each node, for the message of a failed start. */
    private fun startLogs(): String =
        runCatching {
            val script = Docker.run("logs", "--tail", "20", container, timeout = 30.seconds).output
            val nodes = ports.joinToString(" ") { "/data/$it/valkey.log" }
            script + "\n" + Docker.run("exec", container, "sh", "-c", "tail -n 20 $nodes", timeout = 30.seconds).output
        }.getOrElse { "No logs: ${it.javaClass.simpleName}" }

    private fun awaitNodes() {
        for (port in ports) {
            awaitCondition("the cluster node on port $port is ok with all the slots assigned", timeout = 90.seconds) {
                val info = Docker.run("exec", container, "valkey-cli", "-p", "$port", "cluster", "info", timeout = 30.seconds).output
                "cluster_state:ok" in info && "cluster_slots_assigned:16384" in info
            }
        }
        if (replicas) awaitReplication()
    }

    /** Waits until every node knows the three primaries and their replicas, and each replica follows its primary. */
    private fun awaitReplication() {
        for (port in ports) {
            awaitCondition("the node on port $port sees three primaries and three replicas, in sync", timeout = 90.seconds) {
                val nodes = nodes(port)
                nodes.count { it.primary } == 3 &&
                    nodes.count { !it.primary } == 3 &&
                    (replicationInfo(port)["role"] == "master" || replicationInfo(port)["master_link_status"] == "up")
            }
        }
    }

    /** The command that starts the node on [port] in the background, the same at the first start and after [stopNode]. */
    private fun nodeCommand(port: String): String =
        "valkey-server --port $port --dir /data/$port --cluster-enabled yes --cluster-config-file nodes.conf " +
            "--cluster-announce-ip 127.0.0.1 --appendonly yes --protected-mode no --daemonize yes --logfile /data/$port/valkey.log" +
            (nodeTimeout?.let { " --cluster-node-timeout ${it.inWholeMilliseconds}" } ?: "") +
            // The default waits 5 s for more replicas before the first synchronization.
            (if (replicas) " --repl-diskless-sync-delay 0" else "")

    /** A line of `CLUSTER NODES`: who the node is, whether it is a primary and which slots it holds. */
    private class Node(
        val id: String,
        val port: Int,
        val primary: Boolean,
        val primaryId: String,
        val failed: Boolean,
        val slots: List<IntRange>,
    )

    /** The nodes as the node on [port] sees them. */
    private fun nodes(port: Int): List<Node> =
        cliOnNode(port, "cluster", "nodes").lines().filter { it.isNotBlank() }.map { line ->
            val fields = line.trim().split(" ")
            val flags = fields[2].split(",")
            Node(
                id = fields[0],
                port = fields[1].substringBefore('@').substringAfterLast(':').toInt(),
                primary = "master" in flags,
                primaryId = fields[3],
                failed = "fail" in flags,
                // A slot under migration is written between brackets and is not one the node serves.
                slots =
                    fields.drop(8).filterNot { it.startsWith("[") }.map {
                        it.substringBefore('-').toInt()..it.substringAfter('-').toInt()
                    },
            )
        }

    /** The fields of `INFO replication` of the node on [port]. */
    fun replicationInfo(port: Int): Map<String, String> =
        cliOnNode(port, "info", "replication")
            .lines()
            .filter { ':' in it }
            .associate { it.substringBefore(':') to it.substringAfter(':').trim() }

    /** Whether the server on [port] answers `PING`. */
    fun isAlive(port: Int): Boolean =
        Docker.run("exec", container, "valkey-cli", "-p", "$port", "ping", timeout = 30.seconds).output == "PONG"

    /** The ports of the nodes that answer. */
    fun liveNodes(): List<Int> = ports.filter(::isAlive)

    /** For each of [keys], the port of the primary that holds its slot, as the first live node sees it. */
    fun primariesOf(keys: List<String>): Map<String, Int> {
        val live = liveNodes().first()
        // One `docker exec` for all of them: one per key would take minutes for a few hundred.
        val ask = "for key in \"\$@\"; do valkey-cli -p $live cluster keyslot \"\$key\"; done"
        val slots = Docker.runOk("exec", container, "sh", "-c", ask, "sh", *keys.toTypedArray(), timeout = 60.seconds).lines()
        val primaries = nodes(live).filter { it.primary && !it.failed }
        return keys.zip(slots).associate { (key, slot) ->
            key to primaries.single { node -> node.slots.any { slot.toInt() in it } }.port
        }
    }

    /** The port of the primary that holds the slot of [key]. */
    fun primaryOf(key: String): Int = primariesOf(listOf(key)).getValue(key)

    /** The port of the replica of the primary on [primary]. */
    fun replicaOf(primary: Int): Int {
        val nodes = nodes(liveNodes().first())
        val id = nodes.single { it.port == primary }.id
        return nodes.single { !it.primary && it.primaryId == id }.port
    }

    /** Waits until each replica has applied all that its primary had written when this was called. */
    fun awaitReplicated() {
        for (primary in ports.filter { isAlive(it) && replicationInfo(it)["role"] == "master" }) {
            val written = replicationInfo(primary).getValue("master_repl_offset").toLong()
            val replica = replicaOf(primary)
            awaitCondition("the replica on port $replica reaches the offset $written of its primary on port $primary") {
                (replicationInfo(replica)["slave_repl_offset"]?.toLong() ?: -1) >= written
            }
        }
    }

    /** Kills the node on [port] with `SIGKILL`: unlike `SHUTDOWN`, it does not wait for its replica. */
    fun kill(port: Int) {
        signal(port, "KILL")
        awaitCondition("the node on port $port is dead") { !isAlive(port) }
    }

    /** Sends the signal [name] to the server process of the node on [port], whose id is [pid]. */
    fun signal(
        port: Int,
        name: String,
        pid: Long = processId(port),
    ) {
        Docker.runOk("exec", container, "sh", "-c", "kill -$name $pid", timeout = 30.seconds)
    }

    /** The process id, inside the container, of the server on [port]. A stopped process does not answer: ask before. */
    fun processId(port: Int): Long =
        cliOnNode(port, "info", "server")
            .lines()
            .single { it.startsWith("process_id:") }
            .substringAfter(':')
            .trim()
            .toLong()

    /** Waits until the replica on [port] is a primary and every live node sees the cluster ok with every slot assigned. */
    fun awaitPromoted(
        port: Int,
        timeout: Duration = 60.seconds,
    ) {
        awaitCondition("the replica on port $port is a primary and every live node sees the cluster ok", timeout = timeout) {
            replicationInfo(port)["role"] == "master" &&
                liveNodes().all { node ->
                    val info = cliOnNode(node, "cluster", "info")
                    "cluster_state:ok" in info && "cluster_slots_assigned:16384" in info
                }
        }
    }

    /** `CLUSTER FAILOVER` on the replica on [replica]: an ordered failover, in which its primary takes part. */
    fun failover(replica: Int) {
        val reply = cliOnNode(replica, "cluster", "failover")
        check(reply == "OK") { "CLUSTER FAILOVER on port $replica: $reply" }
    }

    /** The ports of all the nodes: the three primaries, or the six nodes with replicas. */
    val nodePorts: List<Int> get() = ports

    /** Stops one primary (a clean SHUTDOWN that keeps its data) and leaves the other two running. */
    fun stopNode(port: Int) {
        Docker.run("exec", container, "valkey-cli", "-p", "$port", "shutdown", timeout = 30.seconds)
        awaitCondition("the node on port $port stopped") {
            Docker.run("exec", container, "valkey-cli", "-p", "$port", "ping", timeout = 30.seconds).output != "PONG"
        }
    }

    /** Runs a command with `valkey-cli` on the node on [port]; with `-c` among the arguments, it follows `MOVED`. */
    fun cliOnNode(
        port: Int,
        vararg command: String,
    ): String = Docker.runOk("exec", container, "valkey-cli", "-p", "$port", *command, timeout = 30.seconds)

    /**
     * Moves every slot of the primary on [port] to the other two, and waits until every node sees the cluster ok with no
     * slot left on it: the cluster then works without that node.
     */
    fun moveSlotsOff(port: Int) {
        val id = cliOnNode(port, "cluster", "myid")
        val rebalance = arrayOf("--cluster", "rebalance", "127.0.0.1:$port", "--cluster-weight", "$id=0")
        Docker.runOk("exec", container, "valkey-cli", *rebalance, timeout = 120.seconds)
        for (node in ports) {
            awaitCondition("the node on port $node sees the cluster ok with no slot on the node on port $port") {
                // The fields after the eighth of a line of `CLUSTER NODES` are the slots of that node.
                val line = cliOnNode(node, "cluster", "nodes").lines().single { it.startsWith(id) }
                val info = cliOnNode(node, "cluster", "info")
                line.trim().split(" ").size == 8 && "cluster_state:ok" in info && "cluster_slots_assigned:16384" in info
            }
        }
    }

    /** Starts again the primary stopped by [stopNode] and waits until the whole cluster is ok. */
    fun startNode(port: Int) {
        Docker.runOk("exec", container, "sh", "-c", nodeCommand("$port"), timeout = 30.seconds)
        awaitHealthy()
    }

    /**
     * Stops the three nodes (the container), keeps their data and their cluster configuration on the volume, and returns
     * once their ports refuse connections.
     */
    fun stop() {
        Docker.stopContainer(container)
        awaitPortsRefused(ports)
    }

    /** Starts the same container again, on the same ports, and waits until the cluster is ok with every slot assigned. */
    fun startAgain() {
        Docker.startAgainOnSamePort(container)
        awaitHealthy()
    }

    /** The port of the first node, from which a client discovers the others. */
    val port: Int get() = ports.first()

    /** Runs a command with `valkey-cli` on the first node, inside the container. */
    override fun cli(vararg command: String): String =
        Docker.runOk("exec", container, "valkey-cli", "-p", "$port", *command, timeout = 30.seconds)

    /** Runs a command with `valkey-cli` on each of the three nodes, inside the container; one output per node. */
    override fun cliOnEveryNode(vararg command: String): List<String> =
        ports.map { Docker.runOk("exec", container, "valkey-cli", "-p", "$it", *command, timeout = 30.seconds) }

    override fun config(
        password: String?,
        requestTimeout: java.time.Duration,
    ): ValkeyConfig {
        val config =
            ValkeyConfig
                .host("127.0.0.1")
                .withPort(ports.first())
                .withTls(false)
                .withCluster(true)
                .withRequestTimeout(requestTimeout)
        return password?.let { config.withPassword(it) } ?: config
    }

    override fun close() {
        Docker.remove(listOf(container), listOf(volume))
    }

    companion object {
        /**
         * [count] ports from [candidates], no two equal or 10000 apart: a node listens on its port and on that plus 10000,
         * the port of the cluster bus, so such a pair would leave one node unable to start.
         */
        fun freeClusterPorts(
            candidates: () -> Int = Docker::freeClusterPort,
            count: Int = 3,
        ): List<Int> {
            val chosen = mutableListOf<Int>()
            while (chosen.size < count) {
                val port = candidates()
                if (chosen.none { it == port || abs(it - port) == CLUSTER_BUS_OFFSET }) chosen += port
            }
            return chosen
        }

        private const val CLUSTER_BUS_OFFSET = 10_000

        fun start(): ClusterValkey {
            Docker.requireAvailable()
            return ClusterValkey()
        }

        /** Three primaries with one replica each; [nodeTimeout] sets how soon a dead primary is replaced. */
        fun startWithReplicas(nodeTimeout: Duration): ClusterValkey {
            Docker.requireAvailable()
            return ClusterValkey(replicas = true, nodeTimeout = nodeTimeout)
        }
    }
}
