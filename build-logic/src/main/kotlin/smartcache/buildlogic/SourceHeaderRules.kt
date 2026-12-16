// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

// Cabecera de licencia de las fuentes (AT-OS02; PLAN T-0.8b). Función pura: la prueba le pasa el texto de cada
// archivo .kt, .java o .kts del repo.

object SourceHeaderRules {

    private const val SPDX_LINE = "SPDX-License-Identifier: Apache-2.0"
    private const val HEADER_LINES = 3

    /** Archivos sin la cabecera SPDX Apache-2.0 en sus primeras [HEADER_LINES] líneas, ordenados por ruta. */
    fun missingHeader(files: Map<String, String>): List<String> =
        files.entries.sortedBy { it.key }
            .filterNot { (_, text) -> text.lines().take(HEADER_LINES).any { it.contains(SPDX_LINE) } }
            .map { (path, _) -> "$path: falta la cabecera SPDX Apache-2.0 en las primeras líneas" }
}
