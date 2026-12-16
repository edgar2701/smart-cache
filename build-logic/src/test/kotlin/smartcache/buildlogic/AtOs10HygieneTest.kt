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
//
// Las cadenas de ejemplo de este archivo se componen a partir de fragmentos: el escaneo lee este mismo archivo versionado,
// y un literal de ruta de usuario o un correo fuera de noreply aquí haría fallar la propia prueba.

private val USER_PATH = "/" + "Users/alguien/proyecto"
private val IP_NO_LOOPBACK = "10" + ".20.30.40"
private val EVIL_HOST = "evil" + ".example.net"
private val DOC_HOST = "ejemplo-externo" + ".org"
private val LOCAL_HOST = "servicio.interno" + ".local"
private val KEY_HOST = "keyserver" + ".ubuntu.com"
private val PERSONAL_EMAIL = "persona" + "@example.com"
private val COMMITTER_NOREPLY = "noreply" + "@github.com"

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
                "ruta.kt" to "val x = \"$USER_PATH\"",
                "ip.kt" to "val host = \"$IP_NO_LOOPBACK\"",
                "url-codigo.kt" to "val u = \"https://$EVIL_HOST/x\"",
                "url-md.md" to "Ver https://$DOC_HOST/guia",
                "correo.md" to "Contacto: $PERSONAL_EMAIL",
                "secreto.kt" to "val password = \"hunter22x\"",
                "url-kts.kts" to "val s = \"https://$LOCAL_HOST/api\"",
                "host-nombre.md" to "Servidor de claves: $KEY_HOST",
            )
            val esperados = mapOf(
                "ruta.kt" to "ruta de usuario",
                "ip.kt" to "IP no loopback $IP_NO_LOOPBACK",
                "url-codigo.kt" to "host $EVIL_HOST no permitido",
                "url-md.md" to "host $DOC_HOST no permitido",
                "correo.md" to "correo $PERSONAL_EMAIL fuera de noreply",
                "secreto.kt" to "literal de secreto «password»",
                "url-kts.kts" to "host $LOCAL_HOST no permitido",
                "host-nombre.md" to "host $KEY_HOST no permitido",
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
                "$PERSONAL_EMAIL|$COMMITTER_NOREPLY",
                "1+usuario@users.noreply.github.com|$PERSONAL_EMAIL",
            ),
        )
        assertEquals(2, malas.size)
        val buenas = HygieneRules.badIdentities(
            listOf(
                "1+usuario@users.noreply.github.com|$COMMITTER_NOREPLY",
                "1+usuario@users.noreply.github.com|1+usuario@users.noreply.github.com",
            ),
        )
        assertEquals(emptyList<String>(), buenas)
    }
}
