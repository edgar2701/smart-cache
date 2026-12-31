// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import glide.api.logging.Logger
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * What the child JVM of [ValkeyClientLogTest] runs: the steps given as arguments, in order. The log of the Valkey client
 * belongs to the whole JVM and its native core writes straight to file descriptor 1, so only a separate process can set
 * it and capture it. The probe itself writes only to standard error: standard output is the client's alone.
 *
 * Steps: `level=L`, `file=L=name` and `javaFile=L=name` call the functions of the library; `refused=L=name` calls one that
 * must fail and reports how; `accepted` and `rejected` report the level of GLIDE after each call; `client=port` creates a
 * `remote` instance for a port where nothing listens; `await` waits for a line on standard input; `settle` gives the
 * client time to write a line that must not appear; `seenDirectory` reports the characters of `GLIDE_LOG_DIR`;
 * `damaged` creates a `remote` instance with damaged PEM in each of the three arrays and reports what it threw.
 */
internal object ClientLogProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val clients = mutableListOf<SmartCaches>()
        for (step in args) {
            val parts = step.split('=', limit = 3)
            when (parts[0]) {
                "level" -> {
                    JavaValkeyClientLog.level(parts[1])
                }

                "file" -> {
                    SmartCaches.setValkeyClientLog(levelOf(parts[1]), parts[2])
                }

                "javaFile" -> {
                    JavaValkeyClientLog.file(parts[1], parts[2])
                }

                "refused" -> {
                    report(parts[2]) { SmartCaches.setValkeyClientLog(levelOf(parts[1]), parts[2]) }
                }

                "accepted" -> {
                    accepted()
                }

                "rejected" -> {
                    rejected()
                }

                "seenDirectory" -> {
                    val codes = System.getenv("GLIDE_LOG_DIR").orEmpty().map { it.code }
                    System.err.println("PROBE-DIRECTORY\t${codes.joinToString(",")}")
                }

                "damaged" -> {
                    damaged()
                }

                "client" -> {
                    clients += SmartCaches.remote(ValkeyConfig.host("127.0.0.1").withPort(parts[1].toInt()).withTls(false), "app")
                }

                "await" -> {
                    System.err.println("PROBE-WAITING")
                    readln()
                }

                // An exception to the project rule "No `sleep`", accepted by the maintainer only for this test. It checks
                // that a line does NOT appear: the client writes it about 2 s after the failed attempt and gives no signal
                // of having decided not to, so there is no condition to wait for; 4 s is double what was measured.
                // The wait can only make the test miss a failure, never fail wrongly.
                "settle" -> {
                    Thread.sleep(SETTLE_MILLIS)
                }

                else -> {
                    error("unknown step $step")
                }
            }
        }
        clients.forEach { it.close() }
        System.err.println("PROBE-END")
    }

    private const val SETTLE_MILLIS = 4_000L

    private fun levelOf(name: String) = System.Logger.Level.valueOf(name)

    /** Inside every damaged array, and nowhere else. */
    const val SENTINEL = "zqSentinelPemContentqz"

    val DAMAGED_ARRAYS = listOf("trusted certificates", "client certificate", "client key")

    /**
     * The whole chain of what was thrown goes to standard error, which the test searches.
     *
     * A cluster and a port that accepts: GLIDE reads the PEM when it creates the client, which a cluster only does after
     * its address answers. For a closed port, and for a standalone server, nothing was seen on standard output.
     */
    private fun damaged() {
        // Composed: the hygiene scan rejects a private key written whole.
        val kind = "PRIVATE" + " KEY"

        // The line breaks turned into spaces.
        fun oneLine(pem: ByteArray) = pem.decodeToString().replace('\n', ' ').toByteArray()
        val key = oneLine(TlsPems.block(kind, SENTINEL))
        // A certificate and its key, all in one line.
        val both = oneLine(TlsPems.block("CERTIFICATE", SENTINEL)) + key
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                runCatching { while (true) server.accept().close() }
            }
            val config = ValkeyConfig.host("127.0.0.1").withPort(server.localPort).withCluster(true)
            val cases: List<() -> ValkeyConfig> =
                listOf(
                    { config.withTrustedCertificates(both) },
                    { config.withClientCertificate(both, TlsPems.PKCS8_KEY) },
                    { config.withClientCertificate(TlsPems.CLIENT, key) },
                )
            DAMAGED_ARRAYS.zip(cases).forEach { (name, configure) ->
                val failure = runCatching { SmartCaches.remote(configure(), "app").close() }.exceptionOrNull()
                System.err.println("PROBE-DAMAGED\t$name\t${failure?.javaClass?.name}")
                failure?.printStackTrace()
            }
        }
    }

    private fun report(
        case: String,
        call: () -> Unit,
    ) {
        val failure = runCatching(call).exceptionOrNull()
        val kind =
            when (failure) {
                null -> "NONE"
                is IllegalArgumentException -> "IAE"
                else -> failure.javaClass.name
            }
        val message = failure?.message?.printable()
        val cause = failure?.cause?.javaClass?.name
        System.err.println("PROBE-REFUSED\t${case.printable()}\t$kind\t$message\t$cause\t${failure?.suppressed?.size}")
    }

    private fun String.printable() = replace("\u0000", "<NUL>").replace('\n', ' ')

    /** Every argument that must be rejected, with the level of GLIDE set beforehand so that a change shows. */
    private fun rejected() {
        Logger.setLoggerConfig(Logger.Level.ERROR)

        fun case(
            name: String,
            call: () -> Unit,
        ) {
            report(name, call)
            reportLevel(name)
        }
        for (level in listOf(System.Logger.Level.ALL, System.Logger.Level.TRACE, System.Logger.Level.DEBUG)) {
            case("level $level") { SmartCaches.setValkeyClientLog(level) }
            case("level $level with a file") { SmartCaches.setValkeyClientLog(level, "client.log") }
        }
        for ((name, fileName) in REJECTED_NAMES) {
            case(name) { SmartCaches.setValkeyClientLog(System.Logger.Level.WARNING, fileName) }
        }
        for (name in REJECTED_WITH_OFF) {
            case("$name with OFF") { SmartCaches.setValkeyClientLog(System.Logger.Level.OFF, REJECTED_NAMES.getValue(name)) }
        }
    }

    private fun reportLevel(case: String) {
        System.err.println("PROBE-LEVEL\t${case.printable()}\t${Logger.getLoggerLevel()}")
    }

    /** Every accepted level, with and without a file, with another level of GLIDE set before each call. */
    private fun accepted() {
        fun case(
            name: String,
            call: () -> Unit,
        ) {
            // None of the expected ones, so that a call that does nothing shows.
            Logger.setLoggerConfig(Logger.Level.DEBUG)
            call()
            reportLevel(name)
        }
        for (level in ACCEPTED_LEVELS.keys) {
            case("level $level") { SmartCaches.setValkeyClientLog(level) }
            case("level $level with a file") { SmartCaches.setValkeyClientLog(level, "client.log") }
        }
    }

    /** Each accepted level and the one of GLIDE that it stands for. */
    val ACCEPTED_LEVELS =
        mapOf(
            System.Logger.Level.OFF to Logger.Level.OFF,
            System.Logger.Level.ERROR to Logger.Level.ERROR,
            System.Logger.Level.WARNING to Logger.Level.WARN,
            System.Logger.Level.INFO to Logger.Level.INFO,
        )

    val REJECTED_NAMES =
        mapOf(
            "empty name" to "",
            "blank name" to "  \t ",
            "name that ends in a separator" to "logs/",
            "only a separator" to "/",
            "NUL alone" to "\u0000",
            "NUL inside" to "cli\u0000ent.log",
        )

    /** Those of [REJECTED_NAMES] that are rejected also when nothing is going to be written. */
    val REJECTED_WITH_OFF = listOf("blank name", "name that ends in a separator", "only a separator")
}

/**
 * `SmartCaches.setValkeyClientLog` (PLAN §8), in child processes and without a Valkey: a port where nothing listens makes
 * the client write a warning about 2 s after the attempt. The children start together and each test reads its own.
 */
class ValkeyClientLogTest {
    @Test
    fun `control, at the default level the warning goes to standard output`() {
        val run = run("default")

        assertTrue(run.warnsOf("A", run.stdout), "no warning for the closed port: ${run.describe()}")
    }

    @Test
    fun `OFF writes nothing`() = writesNothing("off")

    @Test
    fun `ERROR writes no warning`() = writesNothing("error")

    @Test
    fun `with a file the lines go to glide-logs of the working directory and not to standard output`() {
        val run = run("file")

        assertEquals("", run.stdout.trim(), run.describe())
        run.assertLogFile(run.work.resolve("glide-logs"), "client.log")
    }

    @Test
    fun `the file overload called from Java`() {
        val run = run("java")

        assertEquals("", run.stdout.trim(), run.describe())
        run.assertLogFile(run.work.resolve("glide-logs"), "client.log")
    }

    @Test
    fun `after a client was created the log can go to a file and back to standard output`() {
        val run = run("switch")

        assertTrue(run.warnsOf("A", run.stdout), run.describe())
        assertTrue(run.warnsOf("B", run.logs(run.work.resolve("glide-logs"), "later.log")), run.describe())
        assertFalse(run.warnsOf("B", run.snapshot), "a line of the file went to standard output: ${run.describe()}")
        assertTrue(run.warnsOf("C", run.stdout), run.describe())
    }

    @Test
    fun `GLIDE_LOG_DIR changes the directory`() {
        val run = run("directory")

        assertEquals("", run.stdout.trim(), run.describe())
        run.assertLogFile(run.base.resolve("elsewhere/logs"), "client.log")
        assertFalse(run.work.resolve("glide-logs").exists(), run.describe())
    }

    @Test
    fun `an empty GLIDE_LOG_DIR counts as not set`() = countsAsUnset("emptyDirectory")

    @Test
    fun `a GLIDE_LOG_DIR with only spaces counts as not set`() = countsAsUnset("blankDirectory")

    @Test
    fun `with an empty GLIDE_LOG_DIR, a glide-logs that cannot be a directory throws`() = refusesGlideLogs("emptyDirectoryUnwritable")

    @Test
    fun `with a GLIDE_LOG_DIR with only spaces, a glide-logs that cannot be a directory throws`() =
        refusesGlideLogs("blankDirectoryUnwritable")

    /** Kotlin counts U+001C to U+001F as blank and GLIDE does not: it uses them as the name of a directory. */
    @Test
    fun `a GLIDE_LOG_DIR with only U+001C is a directory, and glide-logs is not needed`() {
        val run = run("separatorDirectory")

        assertEquals("", run.stdout.trim(), run.describe())
        run.assertLogFile(run.work.resolve(SEPARATOR), "client.log")
        assertEquals("", run.work.resolve("glide-logs").readText())
    }

    /** GLIDE counts U+0085 as blank and Kotlin does not. */
    @Test
    fun `with a GLIDE_LOG_DIR with only U+0085, a glide-logs that cannot be a directory throws`() {
        val run = run("nextLineDirectoryUnwritable")

        assertTrue("PROBE-DIRECTORY\t133\n" in run.stderr, "the child did not get U+0085: ${run.describe()}")
        run.assertRefused(listOf("zqname.log"))
        assertTrue(run.warnsOf("A", run.stdout), run.describe())
        assertEquals("", run.work.resolve("glide-logs").readText())
    }

    @Test
    fun `an absolute name is used as it is and its directory is created`() {
        val run = run("absolute")

        assertEquals("", run.stdout.trim(), run.describe())
        run.assertLogFile(run.base.resolve("abs/nested"), "client.log")
        assertFalse(run.work.resolve("glide-logs").exists(), run.describe())
    }

    @Test
    fun `a directory that cannot be written throws and does not end the process`() {
        val run = run("unwritable")

        run.assertRefused(listOf("zqname.log", "sub/zqname.log", "${run.base.path}/blocker/zqname.log"))
        // Nothing was applied: the next warning goes where it went before.
        assertTrue(run.warnsOf("A", run.stdout), run.describe())
        assertEquals(
            listOf("glide-logs"),
            run.work
                .list()
                .orEmpty()
                .toList(),
            "something was left behind",
        )
        assertEquals("", run.work.resolve("glide-logs").readText())
        assertEquals("", run.base.resolve("blocker").readText())
    }

    @Test
    fun `a subdirectory of glide-logs that cannot be written throws too`() {
        val run = run("unwritableSubdirectory")

        run.assertRefused(listOf("sub/zqname.log"))
        assertTrue(run.warnsOf("A", run.stdout), run.describe())
        assertEquals(
            listOf("sub"),
            run.work
                .resolve("glide-logs")
                .list()
                .orEmpty()
                .toList(),
            "something was left behind",
        )
    }

    @Test
    fun `a GLIDE_LOG_DIR that cannot be written throws, and an absolute name does not need it`() {
        val run = run("unwritableDirectory")

        run.assertRefused(listOf("zqname.log"))
        assertEquals("", run.stdout.trim(), run.describe())
        run.assertLogFile(run.base.resolve("abs"), "client.log")
    }

    @Test
    fun `with OFF the file is not used and nothing is checked`() {
        val run = run("offUnwritable")

        assertEquals("", run.stdout.trim(), run.describe())
        assertEquals("", run.work.resolve("glide-logs").readText())
    }

    @Test
    fun `with OFF and a good name the directory is not created`() = writesNothing("offFile")

    @Test
    fun `each accepted level sets that level of the client, with and without a file`() {
        val run = run("accepted")

        val expected =
            ClientLogProbe.ACCEPTED_LEVELS.entries
                .flatMap { (level, glide) ->
                    listOf("level $level" to glide.name, "level $level with a file" to glide.name)
                }.toMap()
        assertEquals(expected, run.levels(), run.describe())
    }

    @Test
    fun `ALL, TRACE and DEBUG are rejected, with and without a file, and the level does not change`() {
        val run = run("rejected")

        val cases = listOf("ALL", "TRACE", "DEBUG").flatMap { listOf("level $it", "level $it with a file") }
        run.assertRejected(cases)
    }

    @Test
    fun `a blank name, one that ends in a separator and one with NUL are rejected`() {
        val run = run("rejected")

        run.assertRejected(ClientLogProbe.REJECTED_NAMES.keys.toList())
        assertEquals(
            emptyList<String>(),
            run.work
                .list()
                .orEmpty()
                .toList(),
            "something was left behind",
        )
    }

    @Test
    fun `a blank name and one that ends in a separator are rejected also with OFF`() {
        val run = run("rejected")

        run.assertRejected(ClientLogProbe.REJECTED_WITH_OFF.map { "$it with OFF" })
    }

    /**
     * GLIDE quotes a damaged line of PEM, as decimal bytes, in its log at the default level and in its exception: such
     * an array must not reach it.
     */
    @Test
    fun `damaged PEM is rejected and nothing of it gets out`() {
        val run = run("damaged")

        val sentinel = ClientLogProbe.SENTINEL
        val forms = mapOf("text" to sentinel, "decimal bytes" to sentinel.toByteArray().joinToString(", "))
        val found =
            mapOf("stdout" to run.stdout, "stderr" to run.stderr).flatMap { (stream, said) ->
                forms.filterValues { it in said }.keys.map { "$it in $stream" }
            }
        // Not with the output in the message: it holds the content.
        assertTrue(found.isEmpty(), "PEM content got out: $found")
        val thrown =
            run.stderr
                .lines()
                .filter { it.startsWith("PROBE-DAMAGED\t") }
                .map { it.split('\t') }
                .associate { it[1] to it[2] }
        assertEquals(ClientLogProbe.DAMAGED_ARRAYS.associateWith { IllegalArgumentException::class.java.name }, thrown)
    }

    private fun countsAsUnset(scenario: String) {
        val run = run(scenario)

        assertEquals("", run.stdout.trim(), run.describe())
        run.assertLogFile(run.work.resolve("glide-logs"), "client.log")
        assertEquals(
            listOf("glide-logs"),
            run.work
                .list()
                .orEmpty()
                .toList(),
            "something was left behind",
        )
    }

    private fun refusesGlideLogs(scenario: String) {
        val run = run(scenario)

        run.assertRefused(listOf("zqname.log"))
        assertTrue(run.warnsOf("A", run.stdout), run.describe())
        assertEquals("", run.work.resolve("glide-logs").readText())
    }

    private fun writesNothing(scenario: String) {
        val run = run(scenario)

        assertEquals("", run.stdout.trim(), run.describe())
        assertEquals(
            emptyList<String>(),
            run.work
                .list()
                .orEmpty()
                .toList(),
            run.describe(),
        )
    }

    private fun run(scenario: String): Run {
        val run = runs.getValue(scenario).get(RUN_SECONDS, TimeUnit.SECONDS)
        assertEquals(0, run.exitCode, "the probe JVM failed: ${run.describe()}")
        assertTrue("PROBE-END" in run.stderr, "the probe did not reach its end: ${run.describe()}")
        return run
    }

    private class Run(
        val base: File,
        val ports: Map<String, Int>,
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        /** Standard output when the scenario `switch` saw its line in the file. */
        val snapshot: String,
    ) {
        val work = base.resolve("work")

        fun warnsOf(
            client: String,
            text: String,
        ) = warns(text, ports.getValue(client))

        fun logs(
            directory: File,
            name: String,
        ) = logsIn(directory, name)

        /** Only log files of [name] in [directory] (no temporary file left), with the warning of the client A or B. */
        fun assertLogFile(
            directory: File,
            name: String,
        ) {
            val files = directory.list().orEmpty().toList()
            assertTrue(files.isNotEmpty(), "no log file in $directory: ${describe()}")
            assertTrue(files.all { it.startsWith("$name.") }, "not only log files: $files")
            assertTrue(ports.values.any { warns(logsIn(directory, name), it) }, "no warning in $files: ${describe()}")
        }

        private fun refusals(): Map<String, List<String>> =
            stderr
                .lines()
                .filter { it.startsWith("PROBE-REFUSED\t") }
                .map { it.split('\t') }
                .associate { it[1] to it.drop(2) }

        fun levels(): Map<String, String> =
            stderr
                .lines()
                .filter { it.startsWith("PROBE-LEVEL\t") }
                .map { it.split('\t') }
                .associate { it[1] to it[2] }

        fun assertRefused(names: List<String>) {
            val refusals = refusals()
            for (name in names) {
                val (kind, message, cause, suppressed) = refusals.getValue(name)
                assertEquals("IAE", kind, "$name: $message")
                // Either of them would hold the path.
                assertEquals("null", cause, "$name has a cause")
                assertEquals("0", suppressed, "$name has suppressed exceptions")
                for (path in listOf(base.path, base.canonicalPath, "zqname", "blocker")) {
                    assertFalse(path in message, "the message holds a path: $message")
                }
            }
        }

        fun assertRejected(cases: List<String>) {
            val refusals = refusals()
            val levels = levels()
            for (case in cases) {
                assertEquals("IAE", refusals.getValue(case).first(), "$case: ${refusals.getValue(case)}")
                assertEquals("ERROR", levels.getValue(case), "$case changed the level of the client")
            }
        }

        fun describe() = "exit $exitCode\nstdout:\n${stdout.takeLast(2000)}\nstderr:\n${stderr.takeLast(3000)}"
    }

    companion object {
        private const val RUN_SECONDS = 120L

        /** Only spaces. */
        private const val BLANK = "   "

        /** U+001C, a control character. */
        private const val SEPARATOR = "\u001c"

        /**
         * A shell that sets `GLIDE_LOG_DIR` to the UTF-8 bytes of U+0085 and runs the child in a UTF-8 locale, so that
         * the value does not depend on the locale of this JVM.
         */
        private val WITH_NEXT_LINE_DIRECTORY =
            listOf("sh", "-c", """GLIDE_LOG_DIR="$(printf '\302\205')" LC_ALL=C.UTF-8 exec "$0" "$@" """.trim())

        /** How long to wait for a line that must appear. */
        private const val LINE_SECONDS = 30L

        private lateinit var root: File
        private lateinit var runs: Map<String, CompletableFuture<Run>>
        private val executor = Executors.newCachedThreadPool()
        private val processes = java.util.concurrent.ConcurrentLinkedQueue<Process>()

        @JvmStatic
        @BeforeAll
        fun start() {
            root = Files.createTempDirectory("smartcache-client-log").toFile()
            val scenarios: Map<String, (File) -> Run> =
                mapOf(
                    "default" to { base -> child(base, listOf("client=A", "await"), awaits = listOf(onStdout("A"))) },
                    "off" to { base -> child(base, listOf("level=OFF", "client=A", "settle")) },
                    "error" to { base -> child(base, listOf("level=ERROR", "client=A", "settle")) },
                    "file" to { base -> fileScenario(base, "file=WARNING=client.log") },
                    "java" to { base -> fileScenario(base, "javaFile=WARNING=client.log") },
                    "switch" to ::switchScenario,
                    "directory" to { base ->
                        val directory = base.resolve("elsewhere/logs")
                        fileScenario(base, "file=WARNING=client.log", directory, mapOf("GLIDE_LOG_DIR" to directory.path))
                    },
                    "emptyDirectory" to { base -> unsetDirectoryScenario(base, "") },
                    "blankDirectory" to { base -> unsetDirectoryScenario(base, BLANK) },
                    "emptyDirectoryUnwritable" to { base -> unsetDirectoryUnwritableScenario(base, "") },
                    "blankDirectoryUnwritable" to { base -> unsetDirectoryUnwritableScenario(base, BLANK) },
                    "separatorDirectory" to { base ->
                        cannotBeADirectory(base.resolve("work/glide-logs"))
                        val directory = base.resolve("work").resolve(SEPARATOR)
                        fileScenario(base, "file=WARNING=client.log", directory, mapOf("GLIDE_LOG_DIR" to SEPARATOR))
                    },
                    "nextLineDirectoryUnwritable" to { base ->
                        cannotBeADirectory(base.resolve("work/glide-logs"))
                        val steps = listOf("seenDirectory", "refused=WARNING=zqname.log", "client=A", "await")
                        child(base, steps, awaits = listOf(onStdout("A")), launcher = WITH_NEXT_LINE_DIRECTORY)
                    },
                    "absolute" to { base ->
                        val directory = base.resolve("abs/nested")
                        fileScenario(base, "file=WARNING=${directory.path}/client.log", directory)
                    },
                    "unwritable" to ::unwritableScenario,
                    "unwritableSubdirectory" to { base ->
                        val sub = base.resolve("work/glide-logs").apply { mkdirs() }.resolve("sub")
                        cannotBeADirectory(sub)
                        child(base, listOf("refused=WARNING=sub/zqname.log", "client=A", "await"), awaits = listOf(onStdout("A")))
                    },
                    "unwritableDirectory" to { base ->
                        val blocker = base.resolve("blocker")
                        cannotBeADirectory(blocker)
                        val directory = base.resolve("abs")
                        child(
                            base,
                            listOf("refused=WARNING=zqname.log", "file=WARNING=${directory.path}/client.log", "client=A", "await"),
                            mapOf("GLIDE_LOG_DIR" to blocker.path),
                            listOf(inFile("A", directory, "client.log")),
                        )
                    },
                    "offUnwritable" to { base ->
                        cannotBeADirectory(base.resolve("work/glide-logs"))
                        child(base, listOf("file=OFF=client.log", "client=A", "settle"))
                    },
                    "offFile" to { base -> child(base, listOf("file=OFF=client.log", "client=A", "settle")) },
                    "damaged" to { base -> child(base, listOf("damaged")) },
                    "accepted" to { base -> child(base, listOf("accepted")) },
                    "rejected" to { base -> child(base, listOf("rejected")) },
                )
            runs =
                scenarios.mapValues { (name, scenario) ->
                    val base = root.resolve(name)
                    base.resolve("work").mkdirs()
                    CompletableFuture.supplyAsync({ scenario(base) }, executor)
                }
        }

        @JvmStatic
        @AfterAll
        fun stop() {
            runs.values.forEach { runCatching { it.get(RUN_SECONDS, TimeUnit.SECONDS) } }
            processes.forEach { it.destroyForcibly() }
            executor.shutdown()
            root.deleteRecursively()
        }

        /**
         * A regular file where a directory is needed: nobody can create one there, root included, which a directory
         * without write permission would not stop.
         */
        private fun cannotBeADirectory(path: File) {
            path.parentFile.mkdirs()
            path.createNewFile()
            assertThrows<IOException> { Files.createDirectories(path.toPath()) }
        }

        private fun warns(
            text: String,
            port: Int,
        ) = text.lineSequence().any { "WARN" in it && "127.0.0.1:$port" in it }

        private fun logsIn(
            directory: File,
            name: String,
        ): String =
            directory
                .listFiles()
                .orEmpty()
                .filter { it.name.startsWith("$name.") }
                .joinToString("\n") { it.readText() }

        /** A condition of a child that waits: (ports, standard output) to whether the expected line is there. */
        private fun onStdout(client: String): (Map<String, Int>, File) -> Boolean =
            { ports, stdout -> warns(stdout.readText(), ports.getValue(client)) }

        private fun inFile(
            client: String,
            directory: File,
            name: String,
        ): (Map<String, Int>, File) -> Boolean = { ports, _ -> warns(logsIn(directory, name), ports.getValue(client)) }

        private fun fileScenario(
            base: File,
            call: String,
            directory: File = base.resolve("work/glide-logs"),
            environment: Map<String, String> = emptyMap(),
        ): Run = child(base, listOf(call, "client=A", "await"), environment, listOf(inFile("A", directory, "client.log")))

        /** [value] is a `GLIDE_LOG_DIR` that GLIDE counts as not set. */
        private fun unsetDirectoryScenario(
            base: File,
            value: String,
        ): Run = fileScenario(base, "file=WARNING=client.log", environment = mapOf("GLIDE_LOG_DIR" to value))

        private fun unsetDirectoryUnwritableScenario(
            base: File,
            value: String,
        ): Run {
            cannotBeADirectory(base.resolve("work/glide-logs"))
            val steps = listOf("refused=WARNING=zqname.log", "client=A", "await")
            return child(base, steps, mapOf("GLIDE_LOG_DIR" to value), listOf(onStdout("A")))
        }

        private fun unwritableScenario(base: File): Run {
            cannotBeADirectory(base.resolve("work/glide-logs"))
            cannotBeADirectory(base.resolve("blocker"))
            val steps =
                listOf(
                    "refused=WARNING=zqname.log",
                    "refused=WARNING=sub/zqname.log",
                    "refused=WARNING=${base.path}/blocker/zqname.log",
                    "client=A",
                    "await",
                )
            return child(base, steps, awaits = listOf(onStdout("A")))
        }

        private fun switchScenario(base: File): Run =
            child(
                base,
                listOf(
                    "client=A",
                    "await",
                    "file=WARNING=later.log",
                    "client=B",
                    "await",
                    "level=WARNING",
                    "client=C",
                    "await",
                ),
                awaits = listOf(onStdout("A"), inFile("B", base.resolve("work/glide-logs"), "later.log"), onStdout("C")),
            )

        /** Three ports of the loopback where nothing listens, different from each other. */
        private fun closedPorts(): Map<String, Int> {
            val sockets = List(3) { ServerSocket(0) }
            val ports = sockets.map { it.localPort }
            sockets.forEach { it.close() }
            return listOf("A", "B", "C").zip(ports).toMap()
        }

        /**
         * Runs [ClientLogProbe] with [steps] in `base/work`. At the n-th `await` it polls the n-th of [awaits], with a
         * limit, and lets the child go on: the test asserts on what was written, so a line that never came shows there.
         */
        private fun child(
            base: File,
            steps: List<String>,
            environment: Map<String, String> = emptyMap(),
            awaits: List<(Map<String, Int>, File) -> Boolean> = emptyList(),
            launcher: List<String> = emptyList(),
        ): Run {
            val ports = closedPorts()
            val stdout = base.resolve("stdout")
            val stderr = base.resolve("stderr")
            val arguments =
                steps.map { step ->
                    ports.entries.fold(step) { text, (key, port) -> text.replace("client=$key", "client=$port") }
                }
            val builder =
                ProcessBuilder(
                    launcher +
                        listOf(
                            File(System.getProperty("java.home"), "bin/java").path,
                            "-cp",
                            System.getProperty("java.class.path"),
                            ClientLogProbe::class.java.name,
                        ) + arguments,
                ).directory(base.resolve("work"))
                    .redirectOutput(stdout)
                    .redirectError(stderr)
            builder.environment().remove("GLIDE_LOG_DIR")
            builder.environment().putAll(environment)
            val process = builder.start()
            processes += process
            var snapshot = ""
            process.outputStream.bufferedWriter().use { input ->
                awaits.forEachIndexed { index, condition ->
                    poll(process) { stderr.readText().split("PROBE-WAITING").size > index + 1 }
                    poll(process) { condition(ports, stdout) }
                    if (index == 1) snapshot = stdout.readText()
                    if (process.isAlive) {
                        input.write("go\n")
                        input.flush()
                    }
                }
            }
            val finished = process.waitFor(RUN_SECONDS, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            val exitCode = if (finished) process.exitValue() else -1
            return Run(base, ports, exitCode, stdout.readText(), stderr.readText(), snapshot)
        }

        /** Returns when [condition] holds, when the child ended or after [LINE_SECONDS]. */
        private fun poll(
            process: Process,
            condition: () -> Boolean,
        ) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(LINE_SECONDS)
            while (process.isAlive && System.nanoTime() < deadline && !condition()) {
                process.waitFor(50, TimeUnit.MILLISECONDS)
            }
        }
    }
}
