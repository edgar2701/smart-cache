// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import java.io.File

/**
 * Hygiene of the public repository (AT-OS10 publicRepoHygiene). It looks in the versioned files for user
 * paths, non-loopback IPs, hosts, email addresses outside noreply and secret literals; and in `git log`, for identities
 * outside noreply. It excludes `PLAN.md`, which contains examples of the patterns themselves.
 * Limitation: hosts are detected in URLs with the http or https scheme and as names with a common TLD; it is not a DNS analysis.
 */
object HygieneRules {
    private const val NOREPLY_DOMAIN = "users.noreply.github.com"
    // Split literal: AT-OS10 scans this same file (see AtOs10HygieneTest).
    private const val COMMITTER_NOREPLY = "noreply" + "@github.com"
    private val SCANNED_SUFFIXES = listOf(".md", ".kt", ".kts", ".java", ".sh", ".yml", ".toml")
    private val EXCLUDED_FILES = setOf("PLAN.md")
    private val USER_PATHS = listOf("/" + "Users/", "/" + "home/", "C:\\Users")
    private val IPV4 = Regex("""(?<![\d.])(?!127\.)(\d{1,3}\.){3}\d{1,3}(?![\d.])""")
    private val URL_HOST = Regex("""https?://([A-Za-z0-9.-]+)""")
    private val BARE_HOST = Regex(
        """(?<![\w@/.-])((?:[a-z0-9-]+\.)+(?:com|org|net|io|dev|info|app|at|uk|de|me|local|lan))(?![\w-])""",
    )
    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val LITERAL_SECRET = Regex("""(?i)\b(password|secret|token)\s*[:=]\s*["'][^"'\s]{4,}["']""")

    /** Whether a versioned file is part of the scan. */
    fun isScanned(path: String): Boolean =
        SCANNED_SUFFIXES.any { path.endsWith(it) } &&
            path !in EXCLUDED_FILES

    /** Hosts allowed in `*.md`: one line per host, without comments. */
    fun parseAllowedHosts(text: String): Set<String> =
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()

    /** Problems of a file with its relative path; empty if the file is clean. */
    fun problemsIn(path: String, text: String, allowedDocHosts: Set<String>): List<String> {
        val problems = mutableListOf<String>()
        USER_PATHS.filter { text.contains(it) }.forEach { problems += "$path: user path «$it»" }
        IPV4.findAll(text).forEach { problems += "$path: non-loopback IP ${it.value}" }
        val isMarkdown = path.endsWith(".md")
        URL_HOST.findAll(text).map { it.groupValues[1].lowercase() }.distinct().forEach { host ->
            if (!isMarkdown || host !in allowedDocHosts) problems += "$path: host $host not allowed"
        }
        // Names without a scheme only in documentation: in code, `java.io` or `kotlin.io` are packages, not hosts.
        if (isMarkdown) {
            BARE_HOST.findAll(text).map { it.groupValues[1].lowercase() }.distinct()
                .filterNot { it in allowedDocHosts }
                .forEach { problems += "$path: host $it not allowed" }
        }
        EMAIL.findAll(text).map { it.value }.filterNot { it.endsWith("@$NOREPLY_DOMAIN") }.distinct().forEach {
            problems += "$path: email $it outside noreply"
        }
        LITERAL_SECRET.findAll(text).forEach { problems += "$path: secret literal «${it.groupValues[1]}»" }
        return problems
    }

    /** Problems of all the given files, read from `root`. */
    fun scan(root: File, paths: List<String>, allowedDocHosts: Set<String>): List<String> =
        paths.flatMap { path -> problemsIn(path, File(root, path).readText(), allowedDocHosts) }

    /**
     * Identities of `git log --format=%ae|%ce`: the author must be a user noreply; the committer, a user noreply
     * or GitHub's noreply identity (the one it assigns to squashes made from the web).
     */
    fun badIdentities(lines: List<String>): List<String> = lines.mapNotNull { line ->
        val (author, committer) = line.split("|").let { it[0] to it.getOrElse(1) { "" } }
        when {
            !author.endsWith("@$NOREPLY_DOMAIN") -> "author outside noreply: $author"
            committer.isNotEmpty() && !committer.endsWith("@$NOREPLY_DOMAIN") && committer != COMMITTER_NOREPLY ->
                "committer outside noreply: $committer"
            else -> null
        }
    }
}
