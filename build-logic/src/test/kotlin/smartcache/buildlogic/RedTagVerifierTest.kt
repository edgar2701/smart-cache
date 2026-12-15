// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// UT-RED-TAG verifyRedIsRed (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN §9.3; PLAN T-0.7). Nivel B: reglas de build,
// sin RED propio. Cada caso NEG rompe una sola regla y comprueba el mensaje de la comprobación.

private const val NOT_IMPLEMENTED = "java.lang.NotImplementedError"
private const val TODO_MESSAGE = "An operation is not implemented: "

private fun todo(task: String) = RedCause(NOT_IMPLEMENTED, TODO_MESSAGE + task)

// Cierre de Depende de un fixture: T-0.6 depende de T-0.5 y T-0.5 de T-0.4; T-9.9 no entra.
private val closure: (String) -> Set<String> = { owner ->
    when (owner) {
        "T-0.6" -> setOf("T-0.5", "T-0.4")
        "T-0.5" -> setOf("T-0.4")
        else -> emptySet()
    }
}

@Tag("UT-RED-TAG")
class RedTagVerifierTest {

    @Test
    fun verifyRedIsRed_passesWithoutRedTests() {
        assertEquals(emptyList<String>(), RedTagVerifier.problems(emptyList(), closure))
    }

    @Test
    fun verifyRedIsRed_acceptsTodoOfOwner() {
        val result = RedResult("AT-K03", "T-0.6", RedOutcome.FAILED, listOf(todo("T-0.6")))
        assertEquals(emptyList<String>(), RedTagVerifier.problems(listOf(result), closure))
    }

    @Test
    fun verifyRedIsRed_acceptsTodoOfTaskInClosure() {
        val result = RedResult("AT-K04", "T-0.6", RedOutcome.FAILED, listOf(todo("T-0.4")))
        assertEquals(emptyList<String>(), RedTagVerifier.problems(listOf(result), closure))
    }

    @Test
    fun verifyRedIsRed_failsWhenRedPasses_neg() {
        val result = RedResult("AT-K05", "T-0.6", RedOutcome.PASSED)
        val problems = RedTagVerifier.problems(listOf(result), closure)
        assertTrue(problems.any { it.startsWith("AT-K05:") && it.contains("pasa en rojo") }, problems.toString())
    }

    @Test
    fun verifyRedIsRed_failsWithoutResult_neg() {
        val result = RedResult("AT-K06", "T-0.6", RedOutcome.MISSING)
        val problems = RedTagVerifier.problems(listOf(result), closure)
        assertTrue(problems.any { it.startsWith("AT-K06:") && it.contains("sin resultado") }, problems.toString())
    }

    @Test
    fun verifyRedIsRed_failsWithoutNotImplementedCause_neg() {
        val other = RedCause("java.lang.IllegalStateException", "fallo cualquiera")
        val result = RedResult("AT-K07", "T-0.6", RedOutcome.FAILED, listOf(other))
        val problems = RedTagVerifier.problems(listOf(result), closure)
        assertTrue(problems.any { it.startsWith("AT-K07:") && it.contains("NotImplementedError") }, problems.toString())
    }

    @Test
    fun verifyRedIsRed_failsWithTodoOutsideClosure_neg() {
        val result = RedResult("AT-K08", "T-0.6", RedOutcome.FAILED, listOf(todo("T-9.9")))
        val problems = RedTagVerifier.problems(listOf(result), closure)
        assertTrue(problems.any { it.startsWith("AT-K08:") && it.contains("T-9.9") }, problems.toString())
    }

    @Test
    fun verifyRedIsRed_timeoutIsToolFailure_neg() {
        val result = RedResult("AT-K09", "T-0.6", RedOutcome.FAILED, listOf(todo("T-0.6")), timedOut = true)
        val problems = RedTagVerifier.problems(listOf(result), closure)
        assertTrue(problems.any { it.startsWith("AT-K09:") && it.contains("fallo de herramienta") }, problems.toString())
    }

    @Test
    fun verifyNoRedLeft_passesWithoutTags() {
        assertEquals(emptyList<String>(), RedTagVerifier.noRedLeft(emptyList()))
    }

    @Test
    fun verifyNoRedLeft_failsWhenTagRemains_neg() {
        val problems = RedTagVerifier.noRedLeft(listOf("AT-K10"))
        assertTrue(problems.any { it.contains("AT-K10") && it.contains("RED") }, problems.toString())
    }

    @Test
    fun planDependencies_closureIsTransitive() {
        val plan = listOf(
            "| ID | Tarea | Depende | Esf. | Pruebas |",
            "|---|---|---|---|---|",
            "| T-0.4 | Cuatro | — | S | — |",
            "| T-0.5 | Cinco | T-0.4 | M | — |",
            "| T-0.6 | Seis | T-0.5 | M | — |",
            "",
            "texto fuera de la tabla",
        )
        val deps = PlanDependencies.parse(plan)
        assertEquals(setOf("T-0.5", "T-0.4"), PlanDependencies.closure(deps, "T-0.6"))
        assertEquals(emptySet<String>(), PlanDependencies.closure(deps, "T-0.4"))
    }
}
