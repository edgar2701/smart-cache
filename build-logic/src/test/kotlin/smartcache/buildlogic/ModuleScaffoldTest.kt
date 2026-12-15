// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// Andamiaje de módulos (PLAN T-0.6, M-3): source sets y compileOnly de los módulos publicados.
// No hay AT-ID propio todavía; es precondición de AT-M10 y AT-M12 (T-0.8b). Los datos salen de una
// configuración real del build raíz, leída con un init script de TestKit.

/** Source sets que todo módulo publicado debe tener (PLAN T-0.6). */
internal val REQUIRED_SOURCE_SETS: List<String> = listOf("integrationTest", "acceptanceTest", "testFixtures")

/** Librería que cada módulo declara como compileOnly y que sus pruebas deben ver (PLAN M-3). */
internal val COMPILE_ONLY_BY_MODULE: Map<String, String> = mapOf(
    "smart-cache-jackson2" to "com.fasterxml.jackson.core:jackson-databind",
    "smart-cache-jackson3" to "tools.jackson.core:jackson-databind",
    "smart-cache-opentelemetry" to "io.opentelemetry:opentelemetry-api",
)

/** Hechos de cada proyecto publicado: source sets, coordenadas de compileOnly y del classpath de test. */
internal data class ScaffoldFacts(
    val sourceSets: Map<String, Set<String>>,
    val compileOnly: Map<String, Set<String>>,
    val testCompile: Map<String, Set<String>>,
)

/** Diferencias con el andamiaje exigido. Vacía cuando todo está. */
internal fun scaffoldProblems(facts: ScaffoldFacts): List<String> {
    val problems = mutableListOf<String>()
    PUBLISHED_MODULES.forEach { module ->
        val present = facts.sourceSets[module].orEmpty()
        REQUIRED_SOURCE_SETS.filter { it !in present }.forEach { problems += "$module sin source set $it" }
    }
    COMPILE_ONLY_BY_MODULE.forEach { (module, coordinate) ->
        if (coordinate !in facts.compileOnly[module].orEmpty()) problems += "$module sin compileOnly $coordinate"
        if (coordinate !in facts.testCompile[module].orEmpty()) problems += "$module: $coordinate no llega al classpath de test"
    }
    return problems
}

/** Lee las líneas SCPROBE|proyecto|tipo|valores que imprime el init script. */
internal fun parseProbe(output: String): ScaffoldFacts {
    val rows = output.lines().filter { it.startsWith("SCPROBE|") }.map { it.split("|") }
    fun byKind(kind: String): Map<String, Set<String>> =
        rows.filter { it[2] == kind }.associate { it[1] to it[3].split(",").filter(String::isNotEmpty).toSet() }
    return ScaffoldFacts(sourceSets = byKind("SS"), compileOnly = byKind("CO"), testCompile = byKind("TI"))
}

// Init script: sin «$» para que Kotlin no interpole la cadena.
private const val PROBE_SCRIPT = """
allprojects {
    afterEvaluate { p ->
        if (!p.name.startsWith('smart-cache-')) return
        def sets = p.extensions.findByName('sourceSets')
        def coords = { String name ->
            def c = p.configurations.findByName(name)
            c == null ? '' : c.allDependencies.collect { it.group + ':' + it.name }.join(',')
        }
        println 'SCPROBE|' + p.name + '|SS|' + (sets == null ? '' : sets.names.join(','))
        println 'SCPROBE|' + p.name + '|CO|' + coords('compileOnly')
        println 'SCPROBE|' + p.name + '|TI|' + coords('testImplementation')
    }
}
"""

/** Configura el build raíz con TestKit (sin daemon compartido) y devuelve los hechos observados. */
internal fun probeRootBuild(workDir: File): ScaffoldFacts {
    val script = File(workDir, "probe.gradle").apply { writeText(PROBE_SCRIPT.trimIndent()) }
    val result = GradleRunner.create()
        .withProjectDir(repoRoot())
        .withArguments("help", "--init-script", script.absolutePath)
        .withTestKitDir(File(workDir, "testkit"))
        .build()
    return parseProbe(result.output)
}

class ModuleScaffoldTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun scaffold_sourceSetsAndCompileOnly_matchRequirements() {
        val facts = probeRootBuild(workDir)
        // Guard: sin datos del probe, la lista de carencias sería igual y el test no probaría nada.
        assertTrue(
            facts.sourceSets.keys.containsAll(PUBLISHED_MODULES),
            "el probe no leyó todos los módulos: ${facts.sourceSets.keys}",
        )

        assertEquals(emptyList<String>(), scaffoldProblems(facts))
    }

    // NEG: un control completo no da problemas; sin integrationTest en core ni compileOnly de jackson2, sí.
    @Test
    fun scaffold_neg_missingSourceSetOrCompileOnly_isReported() {
        val full = COMPILE_ONLY_BY_MODULE.mapValues { setOf(it.value) }
        val complete = ScaffoldFacts(
            sourceSets = PUBLISHED_MODULES.associateWith { REQUIRED_SOURCE_SETS.toSet() },
            compileOnly = full,
            testCompile = full,
        )
        assertEquals(emptyList<String>(), scaffoldProblems(complete))

        val broken = complete.copy(
            sourceSets = complete.sourceSets + ("smart-cache-core" to setOf("acceptanceTest", "testFixtures")),
            compileOnly = full - "smart-cache-jackson2",
        )
        val problems = scaffoldProblems(broken)
        assertTrue(problems.contains("smart-cache-core sin source set integrationTest"), problems.toString())
        assertTrue(
            problems.contains("smart-cache-jackson2 sin compileOnly com.fasterxml.jackson.core:jackson-databind"),
            problems.toString(),
        )
    }
}
