// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File

// AT-OS02 everySourceFileHasSpdxHeader (docs/plan/ACCEPTANCE-TESTS.md, §7; T-0.8b). Cada .kt, .java y .kts del
// repo declara SPDX-License-Identifier: Apache-2.0 en sus primeras líneas.

/**
 * Archivos de código fuente versionados (.kt, .java, .kts), por ruta relativa, con su texto. Se usa git ls-files:
 * un archivo sin versionar en el árbol de trabajo no forma parte del repo y no debe hacer fallar la prueba.
 */
internal fun sourceFilesOfRepo(): Map<String, String> {
    val root = repoRoot()
    val process = ProcessBuilder("git", "ls-files").directory(root).redirectErrorStream(true).start()
    val paths = process.inputStream.bufferedReader().readLines()
    check(process.waitFor() == 0) { "git ls-files falló en ${root.path}: $paths" }
    return paths
        .filter { it.endsWith(".kt") || it.endsWith(".java") || it.endsWith(".kts") }
        .map { File(root, it) }
        .filter { it.isFile }
        .associate { file -> file.relativeTo(root).path to file.readText() }
}

@Tag("AT-OS02")
class AtOs02SpdxTest {

    @Test
    fun everySourceFileHasSpdxHeader() {
        val files = sourceFilesOfRepo()
        // Guard: sin archivos leídos, la comprobación pasaría vacía y no probaría nada.
        assertTrue(files.size >= 40, "solo se leyeron ${files.size} archivos de código fuente")
        assertEquals(emptyList<String>(), SourceHeaderRules.missingHeader(files))
    }

    // NEG: un archivo sin la cabecera, y otro con la cabecera fuera de las primeras líneas, se reportan.
    @Test
    fun everySourceFileHasSpdxHeader_neg() {
        val problems = SourceHeaderRules.missingHeader(
            mapOf(
                "a/Sin.kt" to "package a\n",
                "b/Tarde.kt" to (List(10) { "// relleno" }.joinToString("\n") + "\n// SPDX-License-Identifier: Apache-2.0\n"),
                "c/Bien.kt" to "// SPDX-License-Identifier: Apache-2.0\npackage c\n",
            ),
        )
        assertEquals(
            listOf(
                "a/Sin.kt: falta la cabecera SPDX Apache-2.0 en las primeras líneas",
                "b/Tarde.kt: falta la cabecera SPDX Apache-2.0 en las primeras líneas",
            ),
            problems,
        )
    }
}
