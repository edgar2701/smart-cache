// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File

// AT-OS09 ciWorkflowsAreSecretFreeAndSafe. No workflow uses triggers
// with elevated trust, secrets or self-hosted runners; each job declares `permissions`; actions are pinned by SHA;
// only the CodeQL job grants `security-events: write`.

private fun workflowFiles(): List<File> {
    val files = File(repoRoot(), ".github/workflows").listFiles { f -> f.name.endsWith(".yml") }?.toList().orEmpty()
    // Guard: with no workflows read, the test would pass empty.
    assertTrue(files.isNotEmpty(), "there are no workflows in .github/workflows")
    return files
}

/** A valid job with a step that contains `contenido`; it is the base of each NEG fixture. */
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
            assertEquals(emptyList<String>(), WorkflowRules.forbiddenPatternsIn(text), "$name uses a forbidden pattern")
            assertEquals(emptyList<String>(), WorkflowRules.unpinnedActions(text), "$name has actions without a SHA")
            assertEquals(emptyList<String>(), WorkflowRules.jobsWithoutPermissions(text), "$name has jobs without permissions")
        }
        // security-events: write only in the CodeQL job (which exists in ci.yml).
        val ci = File(repoRoot(), ".github/workflows/ci.yml").readText()
        assertEquals(listOf("codeql"), WorkflowRules.jobsWithSecurityEventsWrite(ci))
    }

    // NEG: one fixture per forbidden pattern must fail.
    @Test
    fun ciWorkflowsAreSecretFreeAndSafe_negPatterns() {
        for (patron in WorkflowRules.FORBIDDEN_PATTERNS) {
            val fixture = workflowConJob(contenido = "      - run: echo $patron")
            assertEquals(listOf(patron), WorkflowRules.forbiddenPatternsIn(fixture), "pattern not detected: $patron")
        }
    }

    // NEG: an action without a SHA, a job without permissions and security-events outside CodeQL are reported.
    @Test
    fun ciWorkflowsAreSecretFreeAndSafe_negOthers() {
        val conTag = workflowConJob(uses = "actions/checkout@v4")
        assertEquals(listOf("actions/checkout@v4"), WorkflowRules.unpinnedActions(conTag))

        val sinPermissions = workflowConJob(permissions = false)
        assertEquals(listOf("job"), WorkflowRules.jobsWithoutPermissions(sinPermissions))

        val securityEvents = workflowConJob(securityEvents = true)
        assertEquals(listOf("job"), WorkflowRules.jobsWithSecurityEventsWrite(securityEvents))
    }
}
