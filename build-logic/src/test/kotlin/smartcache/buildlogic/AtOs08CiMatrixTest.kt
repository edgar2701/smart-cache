// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File

// AT-OS08 ciMatrixCoversSupportedJdks (docs/plan/ACCEPTANCE-TESTS.md, §7; T-0.9). ci.yml ejecuta las pruebas en JDK
// 11, 17 y 21; jackson3 solo en 17 y 21 (DM-4); el job agregador `ci` tiene `needs` sobre todos los jobs requeridos.

private val REQUIRED_CI_NEEDS = listOf("build", "jackson3", "verify", "codeql", "dependency-review")

@Tag("AT-OS08")
class AtOs08CiMatrixTest {

    @Test
    fun ciMatrixCoversSupportedJdks() {
        val ci = File(repoRoot(), ".github/workflows/ci.yml").readText()
        // Guard: sin jobs leídos, las comprobaciones pasarían vacías.
        assertTrue(WorkflowRules.jobs(ci).isNotEmpty(), "ci.yml no tiene jobs")
        assertEquals(listOf(11, 17, 21), WorkflowRules.matrixJdks(ci, "build"))
        assertEquals(listOf(17, 21), WorkflowRules.matrixJdks(ci, "jackson3"))
        assertTrue(
            WorkflowRules.needsOf(ci, "ci").containsAll(REQUIRED_CI_NEEDS),
            "el job ci no tiene needs sobre $REQUIRED_CI_NEEDS: ${WorkflowRules.needsOf(ci, "ci")}",
        )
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
}
