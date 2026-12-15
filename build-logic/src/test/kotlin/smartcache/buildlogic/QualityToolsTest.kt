// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// Cableado de herramientas de calidad (PLAN T-0.6, DM-3): Spotless con ktlint en la raíz y Kover en
// los módulos publicados. Solo cableado: los umbrales de Kover (AT-COV01) son de T-9.5, y koverVerify
// no entra en check ni en build hasta entonces (PLAN §9.3). Los datos salen de una configuración real.

/** Proyecto raíz del build (settings.gradle.kts). */
internal const val ROOT_PROJECT: String = "smart-cache"

/** Versión de una entrada de [versions] del catálogo: la única fuente de versiones del build. */
internal fun catalogVersion(key: String): String =
    Regex("(?m)^$key = \"([^\"]+)\"").find(File(repoRoot(), "gradle/libs.versions.toml").readText())
        ?.groupValues?.get(1)
        ?: error("el catálogo no tiene la versión $key")

/** Hechos observados por proyecto: plugins, tareas de check y build y configuración de Spotless. */
internal data class QualityFacts(
    val projects: Set<String>,
    val spotlessPlugin: Set<String>,
    val koverReady: Set<String>,
    val checkDeps: Map<String, Set<String>>,
    val buildDeps: Map<String, Set<String>>,
    val spotlessConf: Map<String, Set<String>>,
)

/** Diferencias con el cableado exigido. Vacía cuando todo está. */
internal fun qualityProblems(facts: QualityFacts, ktlintVersion: String): List<String> {
    val problems = mutableListOf<String>()
    if (ROOT_PROJECT !in facts.spotlessPlugin) problems += "$ROOT_PROJECT sin plugin com.diffplug.spotless"
    if ("spotlessCheck" !in facts.checkDeps[ROOT_PROJECT].orEmpty()) problems += "$ROOT_PROJECT: spotlessCheck no es dependencia de check"
    val ktlint = "com.pinterest.ktlint:ktlint-cli:$ktlintVersion"
    if (ktlint !in facts.spotlessConf[ROOT_PROJECT].orEmpty()) problems += "$ROOT_PROJECT sin $ktlint en la configuración spotless"

    PUBLISHED_MODULES.filter { it !in facts.koverReady }
        .forEach { problems += "$it sin plugin Kover o sin koverXmlReport" }

    facts.projects.sorted().forEach { p ->
        if ("koverVerify" in facts.checkDeps[p].orEmpty()) problems += "$p: koverVerify en check (solo tras T-9.5)"
        if ("koverVerify" in facts.buildDeps[p].orEmpty()) problems += "$p: koverVerify en build (solo tras T-9.5)"
    }
    return problems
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
        spotlessConf = sets("SPOTLESSCONF"),
    )
}

// Init script: sin «$» para que Kotlin no interpole la cadena.
private const val QUALITY_PROBE_SCRIPT = """
allprojects {
    afterEvaluate { p ->
        if (p.name != 'smart-cache' && !p.name.startsWith('smart-cache-')) return
        def deps = { t -> t == null ? '' : t.taskDependencies.getDependencies(t).collect { it.name }.join(',') }
        def spotlessCfg = p.configurations.findByName('spotless')
        println 'QP|' + p.name + '|SPOTLESS|' + (p.plugins.hasPlugin('com.diffplug.spotless') ? 'yes' : 'no')
        println 'QP|' + p.name + '|KOVER|' + (p.plugins.hasPlugin('org.jetbrains.kotlinx.kover') && p.tasks.findByName('koverXmlReport') != null ? 'yes' : 'no')
        println 'QP|' + p.name + '|CHECK|' + deps(p.tasks.findByName('check'))
        println 'QP|' + p.name + '|BUILD|' + deps(p.tasks.findByName('build'))
        println 'QP|' + p.name + '|SPOTLESSCONF|' + (spotlessCfg == null ? '' : spotlessCfg.allDependencies.collect { it.group + ':' + it.name + ':' + it.version }.join(','))
    }
}
"""

/** Configura el build raíz con TestKit y devuelve los hechos de cableado observados. */
internal fun probeQualityBuild(workDir: File): QualityFacts {
    val script = File(workDir, "quality-probe.gradle").apply { writeText(QUALITY_PROBE_SCRIPT.trimIndent()) }
    val result = GradleRunner.create()
        .withProjectDir(repoRoot())
        .withArguments("help", "--init-script", script.absolutePath)
        .withTestKitDir(File(workDir, "testkit"))
        .build()
    return parseQualityProbe(result.output)
}

class QualityToolsTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun quality_spotlessKtlintAndKoverWiring_matchRequirements() {
        val facts = probeQualityBuild(workDir)
        // Guard: sin datos del probe, la lista de carencias sería igual y el test no probaría nada.
        assertTrue(
            facts.projects.containsAll(PUBLISHED_MODULES + ROOT_PROJECT),
            "el probe no leyó todos los proyectos: ${facts.projects}",
        )

        assertEquals(emptyList<String>(), qualityProblems(facts, catalogVersion("ktlint")))
    }

    // NEG: un cableado completo no da problemas; sin Spotless en la raíz, sin Kover en core y con
    // koverVerify en check de core, cada hueco se reporta con su texto exacto.
    @Test
    fun quality_neg_missingWiring_isReported() {
        val ktlint = catalogVersion("ktlint")
        val complete = QualityFacts(
            projects = PUBLISHED_MODULES.toSet() + ROOT_PROJECT,
            spotlessPlugin = setOf(ROOT_PROJECT),
            koverReady = PUBLISHED_MODULES.toSet(),
            checkDeps = mapOf(ROOT_PROJECT to setOf("spotlessCheck", "test")),
            buildDeps = emptyMap(),
            spotlessConf = mapOf(ROOT_PROJECT to setOf("com.pinterest.ktlint:ktlint-cli:$ktlint")),
        )
        assertEquals(emptyList<String>(), qualityProblems(complete, ktlint))

        val broken = complete.copy(
            spotlessPlugin = emptySet(),
            koverReady = complete.koverReady - "smart-cache-core",
            checkDeps = complete.checkDeps + ("smart-cache-core" to setOf("koverVerify")),
        )
        val problems = qualityProblems(broken, ktlint)
        assertTrue(problems.contains("smart-cache sin plugin com.diffplug.spotless"), problems.toString())
        assertTrue(problems.contains("smart-cache-core sin plugin Kover o sin koverXmlReport"), problems.toString())
        assertTrue(problems.contains("smart-cache-core: koverVerify en check (solo tras T-9.5)"), problems.toString())
    }
}
