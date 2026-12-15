// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

// verifyRedIsRed y verifyNoRedLeft (PLAN §9.3; PLAN T-0.7; UT-RED-TAG). Reglas puras: el build las llama con
// los resultados de los informes JUnit de las tareas *Red y con el cierre de Depende leído de PLAN §11.

private const val NOT_IMPLEMENTED_EXCEPTION = "NotImplementedError"
private const val TODO_PREFIX = "An operation is not implemented: "

enum class RedOutcome { PASSED, FAILED, MISSING }

/** Una excepción de la cadena de causas: clase y mensaje. */
data class RedCause(val className: String, val message: String?)

/** Resultado en rojo de una prueba: su ID, su dueña y la cadena de causas si falló. */
data class RedResult(
    val id: String,
    val owner: String,
    val outcome: RedOutcome,
    val causes: List<RedCause> = emptyList(),
    val timedOut: Boolean = false,
)

object RedTagVerifier {

    /** Problemas de las pruebas RED. Vacía cuando no hay ninguna RED (termina en verde). */
    fun problems(results: List<RedResult>, closureOf: (String) -> Set<String>): List<String> =
        results.mapNotNull { problemOf(it, closureOf) }

    /** Pruebas que aún llevan el tag RED tras la implementación (verifyNoRedLeft). */
    fun noRedLeft(testsWithRedTag: List<String>): List<String> =
        testsWithRedTag.map { "$it tiene el tag RED; verifyNoRedLeft exige que ninguna prueba lo lleve" }

    private fun problemOf(result: RedResult, closureOf: (String) -> Set<String>): String? {
        val id = result.id
        if (result.timedOut) {
            return "$id: timeout de runTest: fallo de herramienta, no una RED válida"
        }
        return when (result.outcome) {
            RedOutcome.MISSING -> "$id: sin resultado en el XML de la tarea *Red"
            RedOutcome.PASSED -> "$id: pasa en rojo (RED que pasa antes de tiempo)"
            RedOutcome.FAILED -> failedProblem(result, closureOf(result.owner) + result.owner)
        }
    }

    private fun failedProblem(result: RedResult, allowed: Set<String>): String? {
        val todos = result.causes
            .filter { it.className.endsWith(NOT_IMPLEMENTED_EXCEPTION) }
            .mapNotNull { it.message }
            .filter { it.startsWith(TODO_PREFIX) }
            .map { it.removePrefix(TODO_PREFIX).trim() }
        if (todos.any { it in allowed }) {
            return null
        }
        if (todos.isNotEmpty()) {
            return "${result.id}: TODO de tarea fuera del cierre de ${result.owner}: ${todos.first()}"
        }
        return "${result.id}: la cadena de causas no contiene NotImplementedError con TODO de " +
            "${result.owner} ni de su cierre de Depende"
    }
}

/** Dependencias de PLAN §11: tabla "| ID | Tarea | Depende | Esf. | Pruebas |". */
object PlanDependencies {

    private val TASK_HEADER = "| ID | Tarea | Depende"

    fun parse(lines: List<String>): Map<String, Set<String>> {
        val deps = mutableMapOf<String, Set<String>>()
        var inTable = false
        for (line in lines) {
            if (line.startsWith(TASK_HEADER)) {
                inTable = true
                continue
            }
            if (!inTable) continue
            if (!line.startsWith("|")) {
                inTable = false
                continue
            }
            val cells = line.split("|").map { it.trim() }
            if (cells.size < 7 || cells[1].startsWith("-") || cells[1] == "ID") continue
            deps[cells[1]] = cells[3]
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "—" && it != "-" }
                .toSet()
        }
        return deps
    }

    /** Cierre transitivo de Depende de [owner], sin incluir [owner]. */
    fun closure(deps: Map<String, Set<String>>, owner: String): Set<String> {
        val seen = mutableSetOf<String>()
        val pending = ArrayDeque(deps[owner].orEmpty().toList())
        while (pending.isNotEmpty()) {
            val next = pending.removeFirst()
            if (seen.add(next)) {
                pending.addAll(deps[next].orEmpty())
            }
        }
        return seen
    }
}
