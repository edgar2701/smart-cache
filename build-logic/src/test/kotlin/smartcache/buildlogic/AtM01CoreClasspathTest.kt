// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// AT-M01 coreRuntimeDependencies_matchClosedList (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN M-2, ADR-007).
// El runtimeClasspath de smart-cache-core solo contiene la lista cerrada de coordenadas (sin versiones).

/** Coordenadas group:name del runtimeClasspath de smart-cache-core, tal como las imprime Gradle. */
internal fun coreRuntimeCoordinates(): List<String> {
    val output = GradleRunner.create()
        .withProjectDir(repoRoot())
        .withArguments(":smart-cache-core:dependencies", "--configuration", "runtimeClasspath")
        .withTestKitDir(testKitHome())
        .build()
        .output
    // Acepta "g:n:versión" y "g:n -> versión" (cuando la versión la fija otro constraint).
    return Regex("""--- ([\w.-]+):([\w.-]+)(?=:|\s|$)""", RegexOption.MULTILINE).findAll(output)
        .map { "${it.groupValues[1]}:${it.groupValues[2]}" }
        .distinct()
        .toList()
}

@Tag("AT-M01")
class AtM01CoreClasspathTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun coreRuntimeDependencies_matchClosedList() {
        val coords = coreRuntimeCoordinates()
        // Guard: sin coordenadas leídas, la lista de problemas sería vacía y la prueba no probaría nada.
        assertTrue(coords.contains("org.jetbrains.kotlin:kotlin-stdlib"), "no se leyó kotlin-stdlib: $coords")
        assertEquals(emptyList<String>(), ModularityRules.coreClasspathViolations(coords))
    }

    // NEG: una coordenada fuera de la lista cerrada se reporta con su nombre.
    @Test
    fun coreRuntimeDependencies_matchClosedList_neg() {
        val problems = ModularityRules.coreClasspathViolations(listOf("com.google.guava:guava"))
        assertTrue(problems.any { it.contains("com.google.guava:guava") }, problems.toString())
    }
}
