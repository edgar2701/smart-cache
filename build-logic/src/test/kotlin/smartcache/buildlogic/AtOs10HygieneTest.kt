// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

// AT-OS10 publicRepoHygiene (docs/plan/ACCEPTANCE-TESTS.md, §7; T-0.9). Los archivos versionados no contienen rutas de
// usuario, hosts, IPs no loopback, correos fuera de noreply ni secretos literales; `git log` tiene solo identidades
// noreply. Los fixtures NEG se generan en un directorio temporal en tiempo de ejecución.

private fun gitLsFiles(root: File): List<String> {
    val process = ProcessBuilder("git", "ls-files").directory(root).redirectErrorStream(true).start()
    val paths = process.inputStream.bufferedReader().readLines()
    check(process.waitFor() == 0) { "git ls-files falló: $paths" }
    return paths
}

private fun gitLogIdentities(root: File): List<String> {
    val process = ProcessBuilder("git", "log", "--format=%ae|%ce").directory(root).redirectErrorStream(true).start()
    val lines = process.inputStream.bufferedReader().readLines()
    check(process.waitFor() == 0) { "git log falló: $lines" }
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
        // Guard: sin archivos escaneados, la comprobación pasaría vacía.
        assertTrue(paths.size >= 20, "solo se escanearon ${paths.size} archivos versionados")
        assertEquals(emptyList<String>(), HygieneRules.scan(root, paths, allowedDocHosts(root)))
        val identities = gitLogIdentities(root)
        assertTrue(identities.isNotEmpty(), "git log no devolvió identidades")
        assertEquals(emptyList<String>(), HygieneRules.badIdentities(identities))
    }

    // NEG: un fixture por patrón debe fallar, escrito en un directorio temporal.
    @Test
    fun publicRepoHygiene_negArchivos() {
        val dir = Files.createTempDirectory("at-os10-").toFile()
        try {
            val fixtures = mapOf(
                "ruta.kt" to "val x = \"/Users/alguien/proyecto\"",
                "ip.kt" to "val host = \"10.20.30.40\"",
                "url-codigo.kt" to "val u = \"https://evil.example.net/x\"",
                "url-md.md" to "Ver https://ejemplo-externo.org/guia",
                "correo.md" to "Contacto: persona@example.com",
                "secreto.kt" to "val password = \"hunter22x\"",
                "url-kts.kts" to "val s = \"https://servicio.interno.local/api\"",
                "host-nombre.md" to "Servidor de claves: keyserver.ubuntu.com",
            )
            val esperados = mapOf(
                "ruta.kt" to "ruta de usuario",
                "ip.kt" to "IP no loopback 10.20.30.40",
                "url-codigo.kt" to "host evil.example.net no permitido",
                "url-md.md" to "host ejemplo-externo.org no permitido",
                "correo.md" to "correo persona@example.com fuera de noreply",
                "secreto.kt" to "literal de secreto «password»",
                "url-kts.kts" to "host servicio.interno.local no permitido",
                "host-nombre.md" to "host keyserver.ubuntu.com no permitido",
            )
            fixtures.forEach { (name, text) -> File(dir, name).writeText(text) }
            val problemas = HygieneRules.scan(dir, fixtures.keys.toList(), allowedDocHosts(repoRoot()))
            for ((name, esperado) in esperados) {
                assertTrue(problemas.any { it.startsWith("$name:") && it.contains(esperado) }, "no detectado en $name: $problemas")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // NEG: identidades fuera de noreply en el autor o en el committer se reportan; las noreply válidas no.
    @Test
    fun publicRepoHygiene_negIdentidades() {
        val malas = HygieneRules.badIdentities(
            listOf(
                "persona@example.com|noreply@github.com",
                "1+usuario@users.noreply.github.com|persona@example.com",
            ),
        )
        assertEquals(2, malas.size)
        val buenas = HygieneRules.badIdentities(
            listOf(
                "1+usuario@users.noreply.github.com|noreply@github.com",
                "1+usuario@users.noreply.github.com|1+usuario@users.noreply.github.com",
            ),
        )
        assertEquals(emptyList<String>(), buenas)
    }
}
