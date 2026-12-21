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
 * Disparadores del workflow: pull_request y push a develop. Tolera el formato YAML: se toma el bloque `on:` (hasta la
 * siguiente clave de primer nivel) y se normalizan espacios, comillas, corchetes, comas y guiones de lista.
 */
private object CI_TRIGGERS {
    private val PUSH_TO_DEVELOP = Regex("""\bpush:?\s+branches:?(\s+[\w/*.]+)*?\s+develop\b""")

    fun containsMatchIn(text: String): Boolean {
        val lines = ("\n" + text).substringAfter("\non:", missingDelimiterValue = "").lines()
        val block = (listOf(lines.first()) + lines.drop(1).takeWhile { it.isEmpty() || it[0].isWhitespace() }).joinToString("\n")
        val normalized = block.replace(Regex("""['"\[\],\-]|\s+"""), " ").replace(Regex("""\s+"""), " ")
        return normalized.contains("pull_request") && PUSH_TO_DEVELOP.containsMatchIn(normalized)
    }
}
private val REQUIRED_CI_NEEDS = listOf("build", "codeql", "dependency-review")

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
}
