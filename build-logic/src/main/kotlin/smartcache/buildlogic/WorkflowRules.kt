// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

/**
 * Rules about the workflows in `.github/workflows/` (AT-OS08, AT-OS09). They are textual checks, not a YAML
 * parser: a job is a block that starts at the line `  <id>:` under `jobs:` and ends at the next job.
 */
object WorkflowRules {
    private val JOB_HEADER = Regex("""^  ([A-Za-z0-9_-]+):\s*$""", RegexOption.MULTILINE)
    private val USES_REF = Regex("""^\s*(?:-\s+)?uses:\s*(\S+)""", RegexOption.MULTILINE)
    private val FULL_SHA = Regex("""[0-9a-f]{40}""")
    private val JOB_PERMISSIONS = Regex("""^    permissions:""", RegexOption.MULTILINE)
    private val SECURITY_EVENTS_WRITE = Regex("""security-events:\s*write""")

    /** Patterns that no PR workflow may use (AT-OS09). */
    val FORBIDDEN_PATTERNS: List<String> = listOf(
        "pull_request_target",
        "workflow_run",
        "issue_comment",
        "secrets: inherit",
        "secrets.",
        "self-hosted",
    )

    /** Block of each job: id → text of the job, in order of appearance. */
    fun jobs(text: String): Map<String, String> {
        val body = ("\n" + text).substringAfter("\njobs:", missingDelimiterValue = "")
        val headers = JOB_HEADER.findAll(body).toList()
        return headers.mapIndexed { index, header ->
            val end = if (index + 1 < headers.size) headers[index + 1].range.first else body.length
            header.groupValues[1] to body.substring(header.range.last + 1, end)
        }.toMap()
    }

    /** Patterns of [FORBIDDEN_PATTERNS] that appear in the text. */
    fun forbiddenPatternsIn(text: String): List<String> = FORBIDDEN_PATTERNS.filter { text.contains(it) }

    /** `uses:` references that are not pinned to a full 40-character SHA (local `./` actions do not count). */
    fun unpinnedActions(text: String): List<String> =
        USES_REF.findAll(text).map { it.groupValues[1] }
            .filterNot { it.startsWith("./") }
            .filterNot { FULL_SHA.matches(it.substringAfter('@', "")) }
            .toList()

    /** Jobs without `permissions:` declared in the job itself. */
    fun jobsWithoutPermissions(text: String): List<String> =
        jobs(text).filterValues { !JOB_PERMISSIONS.containsMatchIn(it) }.keys.toList()

    /** Jobs that grant `security-events: write`. */
    fun jobsWithSecurityEventsWrite(text: String): List<String> =
        jobs(text).filterValues { SECURITY_EVENTS_WRITE.containsMatchIn(it) }.keys.toList()

    /** Values of the `jdk:` matrix of the given job; empty if the job does not exist or has no matrix. */
    fun matrixJdks(text: String, job: String): List<Int> {
        val block = jobs(text)[job] ?: return emptyList()
        val values = Regex("""jdk:\s*\[([^\]]*)]""").find(block)?.groupValues?.get(1) ?: return emptyList()
        return values.split(",").mapNotNull { it.trim().toIntOrNull() }
    }

    /** Jobs in `needs:` of the given job, as an inline or a block list. */
    fun needsOf(text: String, job: String): List<String> {
        val block = jobs(text)[job] ?: return emptyList()
        Regex("""needs:\s*\[([^\]]*)]""").find(block)?.let { inline ->
            return inline.groupValues[1].split(",").map { it.trim() }.filter { it.isNotEmpty() }
        }
        val items = Regex("""^    needs:\s*\n((?:      - .*\n?)+)""", RegexOption.MULTILINE).find(block)
            ?.groupValues?.get(1) ?: return emptyList()
        return Regex("""- (\S+)""").findAll(items).map { it.groupValues[1] }.toList()
    }
}
