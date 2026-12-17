// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

// Lectura de las pruebas RED para verifyRedIsRed (PLAN §9.3; PLAN T-0.7). Sin dependencias: texto de las fuentes,
// filas de ACCEPTANCE-TESTS y líneas de los informes JUnit.

object RedScan {

    private val RED_METHOD = Regex("""@Tag\("RED"\)[\s\S]*?fun\s+(\w+)\s*\(""")
    private val TEST_ID_PREFIX = Regex("""^((?:AT|AD|CT|UT|IT|INV)-[A-Za-z0-9][A-Za-z0-9-]*)""")
    private val TASK_ID = Regex("""^T-[0-9A-Za-z.]+$""")
    private val CAUSE_LINE = Regex("""^\s*(?:Caused by: |Suppressed: )?([A-Za-z_$][\w.$]*(?:Error|Exception|Throwable))(?::\s*(.*))?$""")

    /** Nombres de las funciones marcadas con @Tag("RED") en el texto de un archivo de prueba. */
    fun redMethodNames(source: String): List<String> =
        RED_METHOD.findAll(source).map { it.groupValues[1] }.toList()

    /**
     * ID de ACCEPTANCE-TESTS que da nombre a un método: el ID con «_» en lugar de «-» es el prefijo del
     * nombre, seguido de «_» o del final. Gana el ID más largo.
     */
    fun idForMethod(method: String, ids: Collection<String>): String? =
        ids.filter { id ->
            val prefix = id.replace("-", "_")
            method == prefix || method.startsWith("${prefix}_")
        }.maxByOrNull { it.length }

    /** Dueña de cada prueba de las filas de ACCEPTANCE-TESTS. Las filas sin dueña (casos) no cuentan. */
    fun acceptanceOwners(lines: List<String>): Map<String, String> {
        val owners = linkedMapOf<String, String>()
        for (line in lines) {
            if (!line.startsWith("|")) continue
            val cells = line.split("|").map { it.trim() }
            if (cells.size < 5) continue
            val id = TEST_ID_PREFIX.find(cells[1])?.groupValues?.get(1) ?: continue
            val owner = cells.drop(2).firstOrNull { TASK_ID.matches(it) } ?: continue
            owners.putIfAbsent(id, owner)
        }
        return owners
    }

    /** Excepciones de la cadena de causas de un informe de fallo, en el orden en que aparecen. */
    fun causesOf(report: String): List<RedCause> =
        report.lines().mapNotNull { line ->
            CAUSE_LINE.find(line)?.let { match ->
                val message = match.groupValues[2].takeIf { it.isNotEmpty() }
                RedCause(match.groupValues[1], message)
            }
        }

    /** Un fallo de runTest por tiempo agotado es un fallo de herramienta, no una RED válida. */
    fun isTimeout(causes: List<RedCause>): Boolean =
        causes.any { cause ->
            cause.className.contains("TimeoutCancellationException") ||
                cause.className.contains("UncompletedCoroutinesError") ||
                cause.message?.contains("timed out", ignoreCase = true) == true
        }
}
