// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

/**
 * Reglas sobre los workflows de `.github/workflows/` (AT-OS08, AT-OS09; PLAN T-0.9). Son comprobaciones textuales, no un parser
 * de YAML: un job es un bloque que empieza en la línea `  <id>:` bajo `jobs:` y termina en el siguiente job.
 */
object WorkflowRules {
    private val JOB_HEADER = Regex("""^  ([A-Za-z0-9_-]+):\s*$""", RegexOption.MULTILINE)
    private val USES_REF = Regex("""^\s*(?:-\s+)?uses:\s*(\S+)""", RegexOption.MULTILINE)
    private val FULL_SHA = Regex("""[0-9a-f]{40}""")
    private val JOB_PERMISSIONS = Regex("""^    permissions:""", RegexOption.MULTILINE)
    private val SECURITY_EVENTS_WRITE = Regex("""security-events:\s*write""")

    /** Patrones que ningún workflow de PR puede usar (AT-OS09). */
    val FORBIDDEN_PATTERNS: List<String> = listOf(
        "pull_request_target",
        "workflow_run",
        "issue_comment",
        "secrets: inherit",
        "secrets.",
        "self-hosted",
    )

    /** Bloque de cada job: id → texto del job, en orden de aparición. */
    fun jobs(text: String): Map<String, String> {
        val body = ("\n" + text).substringAfter("\njobs:", missingDelimiterValue = "")
        val headers = JOB_HEADER.findAll(body).toList()
        return headers.mapIndexed { index, header ->
            val end = if (index + 1 < headers.size) headers[index + 1].range.first else body.length
            header.groupValues[1] to body.substring(header.range.last + 1, end)
        }.toMap()
    }

    /** Patrones de [FORBIDDEN_PATTERNS] que aparecen en el texto. */
    fun forbiddenPatternsIn(text: String): List<String> = FORBIDDEN_PATTERNS.filter { text.contains(it) }

    /** Referencias `uses:` que no están fijadas a un SHA completo de 40 caracteres (las acciones locales `./` no cuentan). */
    fun unpinnedActions(text: String): List<String> =
        USES_REF.findAll(text).map { it.groupValues[1] }
            .filterNot { it.startsWith("./") }
            .filterNot { FULL_SHA.matches(it.substringAfter('@', "")) }
            .toList()

    /** Jobs sin `permissions:` declarado en el propio job. */
    fun jobsWithoutPermissions(text: String): List<String> =
        jobs(text).filterValues { !JOB_PERMISSIONS.containsMatchIn(it) }.keys.toList()

    /** Jobs que conceden `security-events: write`. */
    fun jobsWithSecurityEventsWrite(text: String): List<String> =
        jobs(text).filterValues { SECURITY_EVENTS_WRITE.containsMatchIn(it) }.keys.toList()

    /** Valores de la matriz `jdk:` del job indicado; vacío si el job no existe o no tiene matriz. */
    fun matrixJdks(text: String, job: String): List<Int> {
        val block = jobs(text)[job] ?: return emptyList()
        val values = Regex("""jdk:\s*\[([^\]]*)]""").find(block)?.groupValues?.get(1) ?: return emptyList()
        return values.split(",").mapNotNull { it.trim().toIntOrNull() }
    }

    /** Jobs de `needs:` del job indicado, en forma de lista inline o de bloque. */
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
