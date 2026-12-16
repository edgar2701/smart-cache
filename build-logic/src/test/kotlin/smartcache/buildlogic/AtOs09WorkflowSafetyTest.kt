// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File

// AT-OS09 ciWorkflowsAreSecretFreeAndSafe (docs/plan/ACCEPTANCE-TESTS.md, §7; T-0.9). Ningún workflow usa disparadores
// de confianza elevada, secretos ni runners propios; cada job declara `permissions`; las acciones van fijadas por SHA;
// solo el job de CodeQL concede `security-events: write`.

private fun workflowFiles(): List<File> {
    val files = File(repoRoot(), ".github/workflows").listFiles { f -> f.name.endsWith(".yml") }?.toList().orEmpty()
    // Guard: sin workflows leídos, la prueba pasaría vacía.
    assertTrue(files.isNotEmpty(), "no hay workflows en .github/workflows")
    return files
}

/** Un job válido con un paso que contiene `contenido`; sirve de base a cada fixture NEG. */
private fun workflowConJob(
    contenido: String = "      - run: echo ok",
    uses: String = "actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1",
    permissions: Boolean = true,
    securityEvents: Boolean = false,
): String = buildString {
    appendLine("name: fixture")
    appendLine("on:")
    appendLine("  pull_request:")
    appendLine("jobs:")
    appendLine("  job:")
    appendLine("    runs-on: ubuntu-latest")
    if (permissions) {
        appendLine("    permissions:")
        appendLine("      contents: read")
        if (securityEvents) appendLine("      security-events: write")
    }
    appendLine("    steps:")
    appendLine("      - uses: $uses")
    appendLine(contenido)
}

@Tag("AT-OS09")
class AtOs09WorkflowSafetyTest {

    @Test
    fun ciWorkflowsAreSecretFreeAndSafe() {
        val workflows = workflowFiles()
        for (file in workflows) {
            val text = file.readText()
            val name = file.name
            assertEquals(emptyList<String>(), WorkflowRules.forbiddenPatternsIn(text), "$name usa un patrón prohibido")
            assertEquals(emptyList<String>(), WorkflowRules.unpinnedActions(text), "$name tiene acciones sin SHA")
            assertEquals(emptyList<String>(), WorkflowRules.jobsWithoutPermissions(text), "$name tiene jobs sin permissions")
        }
        // security-events: write solo en el job de CodeQL (que existe en ci.yml).
        val ci = File(repoRoot(), ".github/workflows/ci.yml").readText()
        assertEquals(listOf("codeql"), WorkflowRules.jobsWithSecurityEventsWrite(ci))
    }

    // NEG: un fixture por patrón prohibido debe fallar.
    @Test
    fun ciWorkflowsAreSecretFreeAndSafe_negPatrones() {
        for (patron in WorkflowRules.FORBIDDEN_PATTERNS) {
            val fixture = workflowConJob(contenido = "      - run: echo $patron")
            assertEquals(listOf(patron), WorkflowRules.forbiddenPatternsIn(fixture), "patrón no detectado: $patron")
        }
    }

    // NEG: una acción sin SHA, un job sin permissions y security-events fuera de CodeQL se reportan.
    @Test
    fun ciWorkflowsAreSecretFreeAndSafe_negOtros() {
        val conTag = workflowConJob(uses = "actions/checkout@v4")
        assertEquals(listOf("actions/checkout@v4"), WorkflowRules.unpinnedActions(conTag))

        val sinPermissions = workflowConJob(permissions = false)
        assertEquals(listOf("job"), WorkflowRules.jobsWithoutPermissions(sinPermissions))

        val securityEvents = workflowConJob(securityEvents = true)
        assertEquals(listOf("job"), WorkflowRules.jobsWithSecurityEventsWrite(securityEvents))
    }
}
