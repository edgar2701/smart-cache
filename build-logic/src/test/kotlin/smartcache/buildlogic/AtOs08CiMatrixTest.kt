// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File

// AT-OS08 ciMatrixCoversSupportedJdks. ci.yml ejecuta el build en JDK 11, 17 y 21; el job agregador `ci` tiene `needs`
// sobre todos los jobs requeridos, y se ejecuta en pull requests y en push a `develop`.

/**
 * Disparadores del workflow: clave `pull_request` y `push` solo a la rama `develop`. Tolera el formato YAML (lista en
 * línea o de bloque, con o sin comillas), pero no lo que cambia el significado: la lista de ramas de `push` debe ser
 * exactamente `develop`.
 */
private object CI_TRIGGERS {
    private val PULL_REQUEST_KEY = Regex("""^\s*pull_request:""")
    private val PUSH_KEY = Regex("""^(\s*)push:""")
    private val BRANCHES_KEY = Regex("""^\s*branches:(.*)$""")

    fun containsMatchIn(text: String): Boolean {
        val lines = ("\n" + text).substringAfter("\non:", missingDelimiterValue = "").lines()
        val block = lines.drop(1).takeWhile { it.isEmpty() || it[0].isWhitespace() }
        return block.any { PULL_REQUEST_KEY.containsMatchIn(it) } && pushBranches(block) == listOf("develop")
    }

    /** Ramas de `push`, o null si no hay `push` o no tiene `branches`. */
    private fun pushBranches(block: List<String>): List<String>? {
        val start = block.indexOfFirst { PUSH_KEY.containsMatchIn(it) }
        if (start < 0) return null
        val indent = PUSH_KEY.find(block[start])!!.groupValues[1].length
        val body = block.drop(start + 1).takeWhile { it.isBlank() || it.length - it.trimStart().length > indent }
        val at = body.indexOfFirst { BRANCHES_KEY.containsMatchIn(it) }
        if (at < 0) return null
        val inline = BRANCHES_KEY.find(body[at])!!.groupValues[1]
        val items =
            if (inline.isNotBlank()) {
                listOf(inline)
            } else {
                body.drop(at + 1).takeWhile { it.isBlank() || it.trimStart().startsWith("-") }
            }
        return items.flatMap { it.trim().removePrefix("-").split(",") }
            .map { it.trim().trim('[', ']', ' ').trim('\'', '"') }
            .filter { it.isNotEmpty() }
    }
}
private val REQUIRED_CI_NEEDS = listOf("build", "valkey", "codeql", "dependency-review")

@Tag("AT-OS08")
class AtOs08CiMatrixTest {

    @Test
    fun ciMatrixCoversSupportedJdks() {
        val ci = File(repoRoot(), ".github/workflows/ci.yml").readText()
        // Guard: sin jobs leídos, las comprobaciones pasarían vacías.
        assertTrue(WorkflowRules.jobs(ci).isNotEmpty(), "ci.yml no tiene jobs")
        assertEquals(listOf(11, 17, 21), WorkflowRules.matrixJdks(ci, "build"))
        assertTrue(
            WorkflowRules.needsOf(ci, "ci").containsAll(REQUIRED_CI_NEEDS),
            "el job ci no tiene needs sobre $REQUIRED_CI_NEEDS: ${WorkflowRules.needsOf(ci, "ci")}",
        )
        assertTrue(CI_TRIGGERS.containsMatchIn(ci), "ci.yml no se ejecuta en pull_request y en push a develop")
    }

    // NEG: una matriz sin JDK 21 y un agregador que no espera al job de build se reportan.
    @Test
    fun ciMatrixCoversSupportedJdks_neg() {
        val sinJdk21 = """
            jobs:
              build:
                strategy:
                  matrix:
                    jdk: [11, 17]
              ci:
                needs: [verify]
        """.trimIndent()
        assertEquals(listOf(11, 17), WorkflowRules.matrixJdks(sinJdk21, "build"))
        assertTrue(!WorkflowRules.needsOf(sinJdk21, "ci").containsAll(REQUIRED_CI_NEEDS))
    }

    // POS: formato YAML equivalente (comillas, rama en lista de bloque, orden distinto).
    @Test
    fun ciMatrixCoversSupportedJdks_posFormatoAlternativo() {
        val alternativo = "on:\n  push:\n    branches:\n      - 'develop'\n  pull_request:\npermissions:\n"
        assertTrue(CI_TRIGGERS.containsMatchIn(alternativo))
    }

    // NEG: un workflow que solo se ejecuta en pull_request no cumple.
    @Test
    fun ciMatrixCoversSupportedJdks_negTriggers() {
        assertTrue(!CI_TRIGGERS.containsMatchIn("on:\n  pull_request:\npermissions:\n"))
        assertTrue(!CI_TRIGGERS.containsMatchIn("on:\n  pull_request:\n  push:\n    branches: [main]\n"))
    }

    // NEG: la rama de push debe ser exactamente `develop`, no una lista que la incluya ni un nombre parecido.
    @Test
    fun ciMatrixCoversSupportedJdks_negListaConMain() {
        assertTrue(!CI_TRIGGERS.containsMatchIn(triggers("branches: [main, develop]")))
    }

    @Test
    fun ciMatrixCoversSupportedJdks_negNombreParecido() {
        assertTrue(!CI_TRIGGERS.containsMatchIn(triggers("branches: [develop-old]")))
    }

    @Test
    fun ciMatrixCoversSupportedJdks_negPatron() {
        assertTrue(!CI_TRIGGERS.containsMatchIn(triggers("branches: ['develop/**']")))
    }

    @Test
    fun ciMatrixCoversSupportedJdks_negPullRequestTarget() {
        assertTrue(!CI_TRIGGERS.containsMatchIn("on:\n  pull_request_target:\n  push:\n    branches: [develop]\n"))
    }

    // POS: formatos equivalentes de la misma regla.
    @Test
    fun ciMatrixCoversSupportedJdks_posFormatos() {
        assertTrue(CI_TRIGGERS.containsMatchIn(triggers("branches: [develop]")))
        assertTrue(CI_TRIGGERS.containsMatchIn(triggers("branches: [ 'develop' ]")))
        assertTrue(CI_TRIGGERS.containsMatchIn(triggers("branches: \"develop\"")))
        assertTrue(CI_TRIGGERS.containsMatchIn(triggers("branches:\n      - develop")))
    }

    private fun triggers(branches: String) = "on:\n  pull_request:\n  push:\n    $branches\npermissions:\n"
}
