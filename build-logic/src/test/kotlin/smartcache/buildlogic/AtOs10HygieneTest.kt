// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

// AT-OS10 publicRepoHygiene. The versioned files contain no user paths,
// hosts, non-loopback IPs, email addresses outside noreply or literal secrets; `git log` has only noreply
// identities. The NEG fixtures are generated in a temporary directory at run time.
//
// The example strings of this file are composed from fragments: the scan reads this same versioned file,
// and a user path literal or an email address outside noreply here would make the test itself fail.

private val USER_PATH = "/" + "Users/someone/project"
private val IP_NO_LOOPBACK = "10" + ".20.30.40"
private val EVIL_HOST = "evil" + ".example.net"
private val DOC_HOST = "external-example" + ".org"
private val LOCAL_HOST = "internal.service" + ".local"
private val KEY_HOST = "keyserver" + ".ubuntu.com"
private val PERSONAL_EMAIL = "person" + "@example.com"
private val COMMITTER_NOREPLY = "noreply" + "@github.com"

private fun gitLsFiles(root: File): List<String> {
    val process = ProcessBuilder("git", "ls-files").directory(root).redirectErrorStream(true).start()
    val paths = process.inputStream.bufferedReader().readLines()
    check(process.waitFor() == 0) { "git ls-files failed: $paths" }
    return paths
}

private fun gitLogIdentities(root: File): List<String> {
    val process = ProcessBuilder("git", "log", "--format=%ae|%ce").directory(root).redirectErrorStream(true).start()
    val lines = process.inputStream.bufferedReader().readLines()
    check(process.waitFor() == 0) { "git log failed: $lines" }
    return lines.filter { it.isNotBlank() }.distinct()
}

private fun allowedDocHosts(root: File): Set<String> =
    HygieneRules.parseAllowedHosts(File(root, "docs/plan/allowed-doc-hosts.txt").readText())

@Tag("AT-OS10")
class AtOs10HygieneTest {

    @Test
    fun publicRepoHygiene() {
        val root = repoRoot()
        val paths = gitLsFiles(root).filter { HygieneRules.isScanned(it) }
        // Guard: with no files scanned, the check would pass empty.
        assertTrue(paths.size >= 20, "only ${paths.size} versioned files were scanned")
        assertEquals(emptyList<String>(), HygieneRules.scan(root, paths, allowedDocHosts(root)))
        val identities = gitLogIdentities(root)
        assertTrue(identities.isNotEmpty(), "git log returned no identities")
        assertEquals(emptyList<String>(), HygieneRules.badIdentities(identities))
    }

    // NEG: one fixture per pattern must fail, written in a temporary directory.
    @Test
    fun publicRepoHygiene_negFiles() {
        val dir = Files.createTempDirectory("at-os10-").toFile()
        try {
            val fixtures = mapOf(
                "path.kt" to "val x = \"$USER_PATH\"",
                "ip.kt" to "val host = \"$IP_NO_LOOPBACK\"",
                "url-code.kt" to "val u = \"https://$EVIL_HOST/x\"",
                "url-md.md" to "See https://$DOC_HOST/guide",
                "email.md" to "Contact: $PERSONAL_EMAIL",
                "secret.kt" to "val password = \"hunter22x\"",
                "url-kts.kts" to "val s = \"https://$LOCAL_HOST/api\"",
                "host-name.md" to "Key server: $KEY_HOST",
            )
            val esperados = mapOf(
                "path.kt" to "user path",
                "ip.kt" to "non-loopback IP $IP_NO_LOOPBACK",
                "url-code.kt" to "host $EVIL_HOST not allowed",
                "url-md.md" to "host $DOC_HOST not allowed",
                "email.md" to "email $PERSONAL_EMAIL outside noreply",
                "secret.kt" to "secret literal «password»",
                "url-kts.kts" to "host $LOCAL_HOST not allowed",
                "host-name.md" to "host $KEY_HOST not allowed",
            )
            fixtures.forEach { (name, text) -> File(dir, name).writeText(text) }
            val problemas = HygieneRules.scan(dir, fixtures.keys.toList(), allowedDocHosts(repoRoot()))
            for ((name, esperado) in esperados) {
                assertTrue(problemas.any { it.startsWith("$name:") && it.contains(esperado) }, "not detected in $name: $problemas")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // NEG: identities outside noreply in the author or the committer are reported; valid noreply ones are not.
    @Test
    fun publicRepoHygiene_negIdentities() {
        val malas = HygieneRules.badIdentities(
            listOf(
                "$PERSONAL_EMAIL|$COMMITTER_NOREPLY",
                "1+user@users.noreply.github.com|$PERSONAL_EMAIL",
            ),
        )
        assertEquals(2, malas.size)
        val buenas = HygieneRules.badIdentities(
            listOf(
                "1+user@users.noreply.github.com|$COMMITTER_NOREPLY",
                "1+user@users.noreply.github.com|1+user@users.noreply.github.com",
            ),
        )
        assertEquals(emptyList<String>(), buenas)
    }
}
