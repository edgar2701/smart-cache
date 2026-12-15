// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// AT-M14 qualityToolsWiring (docs/plan/ACCEPTANCE-TESTS.md, §7; REQ-021). Cableado de herramientas de calidad
// (PLAN T-0.6, DM-3): Spotless con ktlint en la raíz y Kover en los módulos publicados. Solo cableado: los
// umbrales de Kover (AT-COV01) son de T-9.5, y koverVerify no entra en check ni en build hasta entonces (PLAN §9.3). Los datos de plugins y tareas salen de una
// configuración real del build; la versión de ktlint se comprueba en el texto del build raíz, porque
// Spotless resuelve ktlint en tiempo de ejecución y no expone su versión en configuración.

/** Proyecto raíz del build (settings.gradle.kts). */
internal const val ROOT_PROJECT: String = "smart-cache"

/** Hechos observados por proyecto: plugins, tareas de check y build. */
internal data class QualityFacts(
    val projects: Set<String>,
    val spotlessPlugin: Set<String>,
    val koverReady: Set<String>,
    val checkDeps: Map<String, Set<String>>,
    val buildDeps: Map<String, Set<String>>,
)

/** Diferencias con el cableado de plugins y tareas exigido. Vacía cuando todo está. */
internal fun qualityProblems(facts: QualityFacts): List<String> {
    val problems = mutableListOf<String>()
    if (ROOT_PROJECT !in facts.spotlessPlugin) problems += "$ROOT_PROJECT sin plugin com.diffplug.spotless"
    if ("spotlessCheck" !in facts.checkDeps[ROOT_PROJECT].orEmpty()) problems += "$ROOT_PROJECT: spotlessCheck no es dependencia de check"

    PUBLISHED_MODULES.filter { it !in facts.koverReady }
        .forEach { problems += "$it sin plugin Kover o sin koverXmlReport" }

    facts.projects.sorted().forEach { p ->
        if ("koverVerify" in facts.checkDeps[p].orEmpty()) problems += "$p: koverVerify en check (solo tras T-9.5)"
        if ("koverVerify" in facts.buildDeps[p].orEmpty()) problems += "$p: koverVerify en build (solo tras T-9.5)"
    }
    return problems
}

/** Diferencias en el build raíz: ktlint debe tomar su versión del catálogo en kotlin y en kotlinGradle. */
internal fun ktlintProblems(rootScript: String): List<String> {
    val fromCatalog = Regex("val ktlintVersion = libs\\.versions\\.ktlint\\.get\\(\\)").containsMatchIn(rootScript)
    val used = Regex("ktlint\\(ktlintVersion\\)").findAll(rootScript).count()
    return if (fromCatalog && used == 2) {
        emptyList()
    } else {
        listOf("build.gradle.kts no pasa la versión de ktlint del catálogo a Spotless en kotlin y kotlinGradle")
    }
}

/** Lee las líneas QP|proyecto|tipo|valor que imprime el init script. */
internal fun parseQualityProbe(output: String): QualityFacts {
    val rows = output.lines().filter { it.startsWith("QP|") }.map { it.split("|") }
    fun sets(kind: String): Map<String, Set<String>> =
        rows.filter { it[2] == kind }.associate { it[1] to it[3].split(",").filter(String::isNotEmpty).toSet() }
    fun flagged(kind: String): Set<String> = rows.filter { it[2] == kind && it[3] == "yes" }.map { it[1] }.toSet()
    return QualityFacts(
        projects = rows.map { it[1] }.toSet(),
        spotlessPlugin = flagged("SPOTLESS"),
        koverReady = flagged("KOVER"),
        checkDeps = sets("CHECK"),
        buildDeps = sets("BUILD"),
    )
}

// Init script: sin «$» para que Kotlin no interpole la cadena.
private const val QUALITY_PROBE_SCRIPT = """
gradle.taskGraph.whenReady {
    rootProject.allprojects { p ->
        if (p.name != 'smart-cache' && !p.name.startsWith('smart-cache-')) return
        def deps = { t -> t == null ? '' : t.taskDependencies.getDependencies(t).collect { it.name }.join(',') }
        println 'QP|' + p.name + '|SPOTLESS|' + (p.plugins.hasPlugin('com.diffplug.spotless') ? 'yes' : 'no')
        println 'QP|' + p.name + '|KOVER|' + (p.plugins.hasPlugin('org.jetbrains.kotlinx.kover') && p.tasks.findByName('koverXmlReport') != null ? 'yes' : 'no')
        println 'QP|' + p.name + '|CHECK|' + deps(p.tasks.findByName('check'))
        println 'QP|' + p.name + '|BUILD|' + deps(p.tasks.findByName('build'))
    }
}
"""

/** Configura el build raíz con TestKit y devuelve los hechos de cableado observados. */
internal fun probeQualityBuild(workDir: File): QualityFacts {
    val script = File(workDir, "quality-probe.gradle").apply { writeText(QUALITY_PROBE_SCRIPT.trimIndent()) }
    val result = GradleRunner.create()
        .withProjectDir(repoRoot())
        .withArguments("help", "--init-script", script.absolutePath)
        .withTestKitDir(testKitHome(workDir))
        .build()
    return parseQualityProbe(result.output)
}

@Tag("AT-M14")
class QualityToolsTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun quality_spotlessAndKoverWiring_matchRequirements() {
        val facts = probeQualityBuild(workDir)
        // Guard: sin datos del probe, la lista de carencias sería igual y el test no probaría nada.
        assertTrue(
            facts.projects.containsAll(PUBLISHED_MODULES + ROOT_PROJECT),
            "el probe no leyó todos los proyectos: ${facts.projects}",
        )

        assertEquals(emptyList<String>(), qualityProblems(facts))
    }

    // NEG: un cableado completo no da problemas; sin Spotless en la raíz, sin Kover en core y con
    // koverVerify en check de core, cada hueco se reporta con su texto exacto.
    @Test
    fun quality_spotlessAndKoverWiring_matchRequirements_neg() {
        val complete = QualityFacts(
            projects = PUBLISHED_MODULES.toSet() + ROOT_PROJECT,
            spotlessPlugin = setOf(ROOT_PROJECT),
            koverReady = PUBLISHED_MODULES.toSet(),
            checkDeps = mapOf(ROOT_PROJECT to setOf("spotlessCheck", "test")),
            buildDeps = emptyMap(),
        )
        assertEquals(emptyList<String>(), qualityProblems(complete))

        val broken = complete.copy(
            spotlessPlugin = emptySet(),
            koverReady = complete.koverReady - "smart-cache-core",
            checkDeps = complete.checkDeps + ("smart-cache-core" to setOf("koverVerify")),
        )
        val problems = qualityProblems(broken)
        assertTrue(problems.contains("smart-cache sin plugin com.diffplug.spotless"), problems.toString())
        assertTrue(problems.contains("smart-cache-core sin plugin Kover o sin koverXmlReport"), problems.toString())
        assertTrue(problems.contains("smart-cache-core: koverVerify en check (solo tras T-9.5)"), problems.toString())
    }

    // ktlint: el build raíz pasa la versión del catálogo a los dos bloques de Spotless. NEG: un literal
    // en uno de ellos, o la versión escrita a mano, falla.
    @Test
    fun ktlint_versionComesFromCatalog() {
        val script = File(repoRoot(), "build.gradle.kts").readText()
        assertEquals(emptyList<String>(), ktlintProblems(script))
    }

    @Test
    fun ktlint_versionComesFromCatalog_neg() {
        val literal = File(repoRoot(), "build.gradle.kts").readText()
            .replace("ktlint(ktlintVersion)", "ktlint(\"1.8.0\")")
        assertTrue(ktlintProblems(literal).isNotEmpty(), "un literal debe fallar")

        val oneBlock = File(repoRoot(), "build.gradle.kts").readText()
            .replaceFirst("ktlint(ktlintVersion)", "")
        assertTrue(ktlintProblems(oneBlock).isNotEmpty(), "un solo bloque debe fallar")
    }
}
