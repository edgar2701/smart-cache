// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import java.io.File

/**
 * Higiene del repositorio público (AT-OS10 publicRepoHygiene; PLAN T-0.9). Busca en los archivos versionados rutas de
 * usuario, IPs no loopback, hosts, correos fuera de noreply y literales de secretos; y en `git log`, identidades fuera
 * de noreply. Excluye el directorio docs/plan/, `PLAN.md` y `RISKS.md`, que contienen ejemplos de los propios patrones.
 * Limitación: los hosts se detectan en URLs con esquema http o https y como nombres con TLD habitual; no es un análisis DNS.
 */
object HygieneRules {
    private const val NOREPLY_DOMAIN = "users.noreply.github.com"
    // Literal partido: este mismo archivo lo escanea AT-OS10 (ver AtOs10HygieneTest).
    private const val COMMITTER_NOREPLY = "noreply" + "@github.com"
    private val SCANNED_SUFFIXES = listOf(".md", ".kt", ".kts", ".java", ".sh", ".yml", ".toml")
    private val EXCLUDED_PREFIXES = listOf("docs/plan/")
    private val EXCLUDED_FILES = setOf("PLAN.md", "RISKS.md")
    private val USER_PATHS = listOf("/" + "Users/", "/" + "home/", "C:\\Users")
    private val IPV4 = Regex("""(?<![\d.])(?!127\.)(\d{1,3}\.){3}\d{1,3}(?![\d.])""")
    private val URL_HOST = Regex("""https?://([A-Za-z0-9.-]+)""")
    private val BARE_HOST = Regex(
        """(?<![\w@/.-])((?:[a-z0-9-]+\.)+(?:com|org|net|io|dev|info|app|at|uk|de|me|local|lan))(?![\w-])""",
    )
    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val LITERAL_SECRET = Regex("""(?i)\b(password|secret|token)\s*[:=]\s*["'][^"'\s]{4,}["']""")

    /** Si un archivo versionado entra en el escaneo. */
    fun isScanned(path: String): Boolean =
        SCANNED_SUFFIXES.any { path.endsWith(it) } &&
            EXCLUDED_PREFIXES.none { path.startsWith(it) } &&
            path !in EXCLUDED_FILES

    /** Hosts permitidos en `*.md`: una línea por host, sin comentarios. */
    fun parseAllowedHosts(text: String): Set<String> =
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()

    /** Problemas de un archivo con su ruta relativa; vacío si el archivo está limpio. */
    fun problemsIn(path: String, text: String, allowedDocHosts: Set<String>): List<String> {
        val problems = mutableListOf<String>()
        USER_PATHS.filter { text.contains(it) }.forEach { problems += "$path: ruta de usuario «$it»" }
        IPV4.findAll(text).forEach { problems += "$path: IP no loopback ${it.value}" }
        val isMarkdown = path.endsWith(".md")
        URL_HOST.findAll(text).map { it.groupValues[1].lowercase() }.distinct().forEach { host ->
            if (!isMarkdown || host !in allowedDocHosts) problems += "$path: host $host no permitido"
        }
        // Nombres sin esquema solo en documentación: en código, `java.io` o `kotlin.io` son paquetes, no hosts.
        if (isMarkdown) {
            BARE_HOST.findAll(text).map { it.groupValues[1].lowercase() }.distinct()
                .filterNot { it in allowedDocHosts }
                .forEach { problems += "$path: host $it no permitido" }
        }
        EMAIL.findAll(text).map { it.value }.filterNot { it.endsWith("@$NOREPLY_DOMAIN") }.distinct().forEach {
            problems += "$path: correo $it fuera de noreply"
        }
        LITERAL_SECRET.findAll(text).forEach { problems += "$path: literal de secreto «${it.groupValues[1]}»" }
        return problems
    }

    /** Problemas de todos los archivos indicados, leídos desde `root`. */
    fun scan(root: File, paths: List<String>, allowedDocHosts: Set<String>): List<String> =
        paths.flatMap { path -> problemsIn(path, File(root, path).readText(), allowedDocHosts) }

    /**
     * Identidades de `git log --format=%ae|%ce`: el autor debe ser noreply de usuario; el committer, noreply de usuario
     * o la identidad noreply de GitHub (la que asigna a los squash desde la web; ADR-031 punto 3e).
     */
    fun badIdentities(lines: List<String>): List<String> = lines.mapNotNull { line ->
        val (author, committer) = line.split("|").let { it[0] to it.getOrElse(1) { "" } }
        when {
            !author.endsWith("@$NOREPLY_DOMAIN") -> "autor fuera de noreply: $author"
            committer.isNotEmpty() && !committer.endsWith("@$NOREPLY_DOMAIN") && committer != COMMITTER_NOREPLY ->
                "committer fuera de noreply: $committer"
            else -> null
        }
    }
}
