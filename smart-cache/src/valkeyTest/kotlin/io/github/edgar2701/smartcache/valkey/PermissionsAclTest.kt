// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.CacheRuntime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

/** The permissions that `docs/permissions.md` gives. */
internal data class DocumentedAcl(
    /** The arguments of `ACL SETUSER` after the user name, `>PASSWORD` included. */
    val rules: List<String>,
    /** What a cluster adds to them. */
    val clusterRule: String,
)

/**
 * The permissions of [document]: the arguments of its only `ACL SETUSER` line, which is in a fenced block, and the rule
 * of the sentence that says what a cluster adds. Fails if either is missing or there is more than one.
 */
internal fun documentedAcl(document: String): DocumentedAcl {
    var fenced = false
    val commands = mutableListOf<Pair<String, Boolean>>()
    for (line in document.lines()) {
        if (line.startsWith("```")) {
            fenced = !fenced
        } else if (line.trimStart().startsWith("ACL SETUSER ")) {
            commands += line.trim() to fenced
        }
    }
    require(commands.size == 1) { "expected one 'ACL SETUSER' line in docs/permissions.md, found ${commands.size}" }
    val (command, inBlock) = commands.single()
    require(inBlock) { "the 'ACL SETUSER' line of docs/permissions.md is not in a fenced block" }
    // "ACL", "SETUSER" and the user name go before the rules.
    val rules = command.split(Regex("\\s+")).drop(3)
    require(rules.count { it == PASSWORD_RULE } == 1) {
        "the 'ACL SETUSER' line of docs/permissions.md does not have one '$PASSWORD_RULE'"
    }
    val sentences = CLUSTER_SENTENCE.findAll(document).map { it.groupValues[1] }.toList()
    require(sentences.size == 1) {
        "expected one sentence 'On a [cluster](cluster.md), add `+...`' in docs/permissions.md, found ${sentences.size}"
    }
    return DocumentedAcl(rules, sentences.single())
}

private const val PASSWORD_RULE = ">PASSWORD"

/** The page says that the client also tries these, and that refusing them does no harm. */
private val HARMLESS_REFUSALS = setOf("client|setinfo", "client|setname")
private val CLUSTER_SENTENCE = Regex("""On a \[cluster]\(cluster\.md\), add `(\+[^`\s]+)`""")

// Tests run in the module directory.
private fun permissionsPage(): String {
    val file = File("../docs/permissions.md")
    assertTrue(file.isFile, "docs/permissions.md does not exist")
    return file.readText()
}

/** The ACL user that `docs/permissions.md` describes is enough for `tiered`, on a standalone server and on a cluster. */
class PermissionsAclTest {
    private val credential = UUID.randomUUID().toString()
    private val documented = documentedAcl(permissionsPage())

    private fun ValkeyFixture.createUser(
        name: String,
        vararg extra: String,
    ) {
        val rules = documented.rules.map { if (it == PASSWORD_RULE) ">$credential" else it }
        cliOnEveryNode("ACL", "SETUSER", name, *rules.toTypedArray(), *extra)
    }

    private fun ValkeyFixture.userConfig(
        name: String,
        cluster: Boolean,
    ) = ValkeyConfig
        .host("127.0.0.1")
        .withPort(config().port)
        .withCredentials(name, credential)
        .withTls(false)
        .withCluster(cluster)

    /**
     * Uses `tiered` as the user [name], closes it and checks that nothing was refused. `put` and `invalidate` throw if
     * Valkey refuses an order, and a refused subscription leaves the instance down. A refused notice only shows in the
     * log of the library, and a refused `UNSUBSCRIBE`, sent by `close()`, only in the `ACL LOG` of Valkey.
     */
    private fun ValkeyFixture.assertNothingRefused(
        name: String,
        cluster: Boolean,
    ) {
        val logger = LinesLogger()
        SmartCaches.connectTiered(userConfig(name, cluster), "my-app", CacheRuntime(logger = logger)).use(::exercise)

        assertEquals(emptyList<String>(), logger.lines.filter { it.startsWith("WARNING") || it.startsWith("ERROR") })
        val refused = cliOnEveryNode("ACL", "LOG").flatMap { refusedTo(name, it) }
        assertEquals(emptyList<String>(), refused.filterNot { it in HARMLESS_REFUSALS }, "refused by Valkey, in ACL LOG")
    }

    /**
     * What `ACL LOG` says was refused to [user]: the command, key or channel of each entry. [log] is the raw output of
     * `valkey-cli`: each field of an entry is a line with its name followed by one with its value.
     */
    private fun refusedTo(
        user: String,
        log: String,
    ): List<String> {
        val lines = log.lines().map { it.trim() }
        val objects = lines.indices.filter { lines[it] == "object" }.map { lines[it + 1] }
        val users = lines.indices.filter { lines[it] == "username" }.map { lines[it + 1] }
        check(objects.size == users.size) { "unexpected ACL LOG:\n$log" }
        return objects.filterIndexed { i, _ -> users[i] == user }
    }

    private fun exercise(caches: SmartCaches) {
        val cache = caches.cache<String, String>("names", source = { "name-$it" }) { ttl = 1.minutes }
        runBlocking {
            // Keys of different slots, so that in a cluster every primary gets orders.
            for (i in 0 until 50) {
                cache.get("k$i")
                cache.put("k$i", "value")
                cache.invalidate("k$i")
            }
        }
        assertFalse(caches.isInOutage())
    }

    @Test
    fun `standalone - the command of the permissions page is enough`() {
        StandaloneValkey.start().use { valkey ->
            valkey.createUser("app")
            valkey.assertNothingRefused("app", cluster = false)
        }
    }

    @Test
    fun `cluster - CLUSTER SLOTS is needed too`() {
        ClusterValkey.start().use { valkey ->
            valkey.createUser("app", documented.clusterRule)
            valkey.createUser("no-slots")
            assertThrows(SmartCacheException::class.java) {
                SmartCaches.tiered(valkey.userConfig("no-slots", cluster = true), "my-app").close()
            }
            valkey.assertNothingRefused("app", cluster = true)
        }
    }
}

/** What [documentedAcl] accepts, without Docker. */
class DocumentedAclTest {
    private val command = "ACL SETUSER my-app on >PASSWORD ~my-app:* +get"
    private val sentence = "On a [cluster](cluster.md), add `+cluster|slots` and run it on every node."

    private fun page(
        block: String = command,
        text: String = sentence,
    ) = "# Permissions\n\n```text\n$block\n```\n\n$text\n"

    private fun rejected(document: String): String =
        assertThrows(IllegalArgumentException::class.java) { documentedAcl(document) }.message.orEmpty()

    @Test
    fun `takes the rules after the user name and the rule of a cluster`() {
        assertEquals(DocumentedAcl(listOf("on", ">PASSWORD", "~my-app:*", "+get"), "+cluster|slots"), documentedAcl(page()))
    }

    @Test
    fun `fails without the command line`() {
        assertTrue("found 0" in rejected(page(block = "PING")))
    }

    @Test
    fun `fails with more than one command line`() {
        assertTrue("found 2" in rejected(page(block = "$command\n$command")))
        assertTrue("found 2" in rejected(page(text = "$sentence\n\n$command")))
    }

    @Test
    fun `fails with the command line outside a fenced block`() {
        assertTrue("not in a fenced block" in rejected("$command\n\n$sentence\n"))
    }

    @Test
    fun `fails without the password placeholder`() {
        assertTrue(">PASSWORD" in rejected(page(block = "ACL SETUSER my-app on nopass +get")))
    }

    @Test
    fun `fails without the sentence of a cluster, or with two`() {
        assertTrue("found 0" in rejected(page(text = "Run it on every node.")))
        assertTrue("found 2" in rejected(page(text = "$sentence\n$sentence")))
    }
}
