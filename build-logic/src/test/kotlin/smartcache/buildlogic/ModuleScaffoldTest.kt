// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// AT-M13 moduleScaffold (docs/plan/ACCEPTANCE-TESTS.md, §7; REQ-010). Source sets, compileOnly, tareas de
// prueba, JUnit, restricción de kotlin-stdlib y validación ABI de los módulos publicados (PLAN T-0.6, M-3).
// Es precondición de AT-M10 y AT-M12 (T-0.8b). Los datos salen de una configuración real del build raíz,
// leída con un init script de TestKit.

/** Source sets que todo módulo publicado debe tener (PLAN T-0.6). */
internal val REQUIRED_SOURCE_SETS: List<String> = listOf("integrationTest", "acceptanceTest", "testFixtures")

/** Tareas de prueba sobre sus source sets, en JUnit Platform (PLAN T-0.6). */
internal val REQUIRED_TEST_TASKS: List<String> = listOf("integrationTest", "acceptanceTest")

/** JDK de las pruebas por defecto: el de la toolchain. Otros se eligen con -PtestJdk (PLAN T-0.6). */
internal const val DEFAULT_TEST_JDK: Int = 21

/** Flag que JDK 21 exige para cargar agentes en caliente (mockk). Solo se pasa con JDK ≥ 21. */
internal const val DYNAMIC_AGENT_FLAG: String = "-XX:+EnableDynamicAgentLoading"

/** Coordenadas JUnit que todo módulo publicado declara en testImplementation (junit-bom, PLAN T-0.6). */
internal val JUNIT_TEST_COORDINATES: List<String> = listOf("org.junit:junit-bom", "org.junit.jupiter:junit-jupiter")

/** Infraestructura de ejecución de JUnit, en testRuntimeOnly (PLAN §9.3). */
internal const val JUNIT_LAUNCHER: String = "org.junit.platform:junit-platform-launcher"

/** Librería que cada módulo declara como compileOnly y que sus pruebas deben ver (PLAN M-3). */
internal val COMPILE_ONLY_BY_MODULE: Map<String, String> = mapOf(
    "smart-cache-jackson2" to "com.fasterxml.jackson.core:jackson-databind",
    "smart-cache-jackson3" to "tools.jackson.core:jackson-databind",
    "smart-cache-opentelemetry" to "io.opentelemetry:opentelemetry-api",
)

/** Una tarea Test observada: framework de JUnit, JDK de ejecución, flag de agente y si ejecuta su source set. */
internal data class TestTaskFacts(
    val framework: String,
    val jdk: Int,
    val agentFlag: Boolean,
    val classesFromSourceSet: Boolean,
)

/** Versión de una entrada de [versions] del catálogo: la única fuente de versiones del build. */
internal fun catalogVersion(key: String): String =
    Regex("(?m)^$key = \"([^\"]+)\"").find(File(repoRoot(), "gradle/libs.versions.toml").readText())
        ?.groupValues?.get(1)
        ?: error("el catálogo no tiene la versión $key")

/** Restricción de kotlin-stdlib en implementation: alinea el stdlib con el plugin Kotlin (PLAN T-0.6, paso 6). */
internal fun stdlibConstraint(): String = "org.jetbrains.kotlin:kotlin-stdlib:" + catalogVersion("kotlin")

/** Hechos de cada proyecto publicado: source sets, coordenadas por configuración y tareas de prueba. */
internal data class ScaffoldFacts(
    val sourceSets: Map<String, Set<String>>,
    val compileOnly: Map<String, Set<String>>,
    val testCompile: Map<String, Set<String>>,
    val testRuntime: Map<String, Set<String>>,
    val testTasks: Map<String, Map<String, TestTaskFacts>>,
    val constraints: Map<String, Set<String>> = emptyMap(),
    val abiEnabled: Set<String> = emptySet(),
    val checkKotlinAbiTask: Set<String> = emptySet(),
    val checkDeps: Map<String, Set<String>> = emptyMap(),
)

/** Diferencias con el andamiaje exigido. Vacía cuando todo está. */
internal fun scaffoldProblems(facts: ScaffoldFacts): List<String> {
    val problems = mutableListOf<String>()
    PUBLISHED_MODULES.forEach { module ->
        val present = facts.sourceSets[module].orEmpty()
        REQUIRED_SOURCE_SETS.filter { it !in present }.forEach { problems += "$module sin source set $it" }

        val tasks = facts.testTasks[module].orEmpty()
        REQUIRED_TEST_TASKS.forEach { name ->
            val task = tasks[name]
            if (task == null) {
                problems += "$module sin tarea $name"
                return@forEach
            }
            if (task.framework != "junit-platform") problems += "$module: $name no usa JUnit Platform"
            if (!task.classesFromSourceSet) problems += "$module: $name no ejecuta las clases de su source set"
            if (task.jdk != DEFAULT_TEST_JDK) problems += "$module: $name usa JDK ${task.jdk} en lugar de $DEFAULT_TEST_JDK"
            if (task.agentFlag != (task.jdk >= DEFAULT_TEST_JDK)) problems += "$module: $name con $DYNAMIC_AGENT_FLAG incorrecto para JDK ${task.jdk}"
        }

        JUNIT_TEST_COORDINATES.filter { it !in facts.testCompile[module].orEmpty() }
            .forEach { problems += "$module sin $it en testImplementation" }
        if (JUNIT_LAUNCHER !in facts.testRuntime[module].orEmpty()) problems += "$module sin $JUNIT_LAUNCHER en testRuntimeOnly"

        val stdlib = stdlibConstraint()
        if (stdlib !in facts.constraints[module].orEmpty()) problems += "$module sin constraint $stdlib en implementation"

        // ABI (DM-3): validación integrada de Kotlin. Sin dump (T-R.1), checkKotlinAbi no puede estar en check.
        if (module !in facts.abiEnabled) problems += "$module sin abiValidation habilitada"
        if (module !in facts.checkKotlinAbiTask) problems += "$module sin tarea checkKotlinAbi"
        if ("checkKotlinAbi" in facts.checkDeps[module].orEmpty()) problems += "$module: checkKotlinAbi en check (solo tras T-R.1)"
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
    // TK|proyecto|tarea|framework|jdk|agente|clasesDelSourceSet
    val tasks = rows.filter { it[2] == "TK" }
        .groupBy({ it[1] }) { row ->
            row[3] to TestTaskFacts(
                framework = row[4],
                jdk = row[5].toInt(),
                agentFlag = row[6] == "agent",
                classesFromSourceSet = row[7] == "true",
            )
        }
        .mapValues { (_, pairs) -> pairs.toMap() }
    return ScaffoldFacts(
        sourceSets = byKind("SS"),
        compileOnly = byKind("CO"),
        testCompile = byKind("TI"),
        testRuntime = byKind("TR"),
        testTasks = tasks,
        constraints = byKind("CS"),
        abiEnabled = rows.filter { it[2] == "AB" && it[3] == "yes" }.map { it[1] }.toSet(),
        checkKotlinAbiTask = rows.filter { it[2] == "AB" && it[4] == "yes" }.map { it[1] }.toSet(),
        checkDeps = byKind("CK"),
    )
}

// Init script: sin «$» para que Kotlin no interpole la cadena.
private const val PROBE_SCRIPT = """
gradle.taskGraph.whenReady {
    rootProject.allprojects { p ->
        if (!p.name.startsWith('smart-cache-')) return
        def sets = p.extensions.findByName('sourceSets')
        def coords = { String name ->
            def c = p.configurations.findByName(name)
            c == null ? '' : c.allDependencies.collect { it.group + ':' + it.name }.join(',')
        }
        println 'SCPROBE|' + p.name + '|SS|' + (sets == null ? '' : sets.names.join(','))
        println 'SCPROBE|' + p.name + '|CO|' + coords('compileOnly')
        println 'SCPROBE|' + p.name + '|TI|' + coords('testImplementation')
        println 'SCPROBE|' + p.name + '|TR|' + coords('testRuntimeOnly')
        def impl = p.configurations.findByName('implementation')
        println 'SCPROBE|' + p.name + '|CS|' + (impl == null ? '' : impl.dependencyConstraints.collect { it.group + ':' + it.name + ':' + it.version }.join(','))
        def abiOn = false
        try { abiOn = p.extensions.getByName('kotlin').abiValidation.enabled.get() } catch (e) { abiOn = false }
        println 'SCPROBE|' + p.name + '|AB|' + (abiOn ? 'yes' : 'no') + '|' + (p.tasks.findByName('checkKotlinAbi') != null ? 'yes' : 'no')
        def chk = p.tasks.findByName('check')
        println 'SCPROBE|' + p.name + '|CK|' + (chk == null ? '' : chk.taskDependencies.getDependencies(chk).collect { it.name }.join(','))
        p.tasks.withType(org.gradle.api.tasks.testing.Test).each { t ->
            def framework = t.options instanceof org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions ? 'junit-platform' : 'other'
            def jdk = t.javaLauncher.get().metadata.languageVersion.asInt()
            def agent = t.jvmArgs.contains('-XX:+EnableDynamicAgentLoading') ? 'agent' : 'no-agent'
            def fromSet = t.testClassesDirs.files.any { it.path.endsWith(t.name) }
            println 'SCPROBE|' + p.name + '|TK|' + t.name + '|' + framework + '|' + jdk + '|' + agent + '|' + fromSet
        }
    }
}
"""

/**
 * Home de Gradle de las ejecuciones de TestKit, sin daemon. Un daemon que sigue vivo escribe en esa home
 * mientras JUnit borra el @TempDir, y la limpieza falla. `--no-daemon` no es válido en TestKit, así que se
 * fija con gradle.properties de la propia home.
 */
internal fun testKitHome(workDir: File): File =
    File(workDir, "testkit").apply {
        mkdirs()
        File(this, "gradle.properties").writeText("org.gradle.daemon=false\n")
    }

/** Configura el build raíz con TestKit (sin daemon) y devuelve los hechos observados. */
internal fun probeRootBuild(workDir: File): ScaffoldFacts {
    val script = File(workDir, "probe.gradle").apply { writeText(PROBE_SCRIPT.trimIndent()) }
    val result = GradleRunner.create()
        .withProjectDir(repoRoot())
        .withArguments("help", "--init-script", script.absolutePath)
        .withTestKitDir(testKitHome(workDir))
        .build()
    return parseProbe(result.output)
}

@Tag("AT-M13")
class ModuleScaffoldTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun scaffold_matchesRequirements() {
        val facts = probeRootBuild(workDir)
        // Guard: sin datos del probe, la lista de carencias sería igual y el test no probaría nada.
        assertTrue(
            facts.sourceSets.keys.containsAll(PUBLISHED_MODULES),
            "el probe no leyó todos los módulos: ${facts.sourceSets.keys}",
        )

        assertEquals(emptyList<String>(), scaffoldProblems(facts))
    }

    // NEG: un control completo no da problemas; cada hueco se reporta con su texto exacto.
    @Test
    fun scaffold_matchesRequirements_neg() {
        val full = COMPILE_ONLY_BY_MODULE.mapValues { setOf(it.value) }
        val testTask = TestTaskFacts(framework = "junit-platform", jdk = DEFAULT_TEST_JDK, agentFlag = true, classesFromSourceSet = true)
        val complete = ScaffoldFacts(
            sourceSets = PUBLISHED_MODULES.associateWith { REQUIRED_SOURCE_SETS.toSet() },
            compileOnly = full,
            testCompile = PUBLISHED_MODULES.associateWith { JUNIT_TEST_COORDINATES.toSet() + full[it].orEmpty() },
            testRuntime = PUBLISHED_MODULES.associateWith { setOf(JUNIT_LAUNCHER) },
            testTasks = PUBLISHED_MODULES.associateWith { REQUIRED_TEST_TASKS.associateWith { testTask } },
            constraints = PUBLISHED_MODULES.associateWith { setOf(stdlibConstraint()) },
            abiEnabled = PUBLISHED_MODULES.toSet(),
            checkKotlinAbiTask = PUBLISHED_MODULES.toSet(),
        )
        assertEquals(emptyList<String>(), scaffoldProblems(complete))

        val coreTasks = complete.testTasks.getValue("smart-cache-core") - "integrationTest"
        val broken = complete.copy(
            sourceSets = complete.sourceSets + ("smart-cache-core" to setOf("acceptanceTest", "testFixtures")),
            compileOnly = full - "smart-cache-jackson2",
            testCompile = complete.testCompile + ("smart-cache-jackson2" to setOf("org.junit.jupiter:junit-jupiter")),
            testRuntime = complete.testRuntime + ("smart-cache-opentelemetry" to emptySet()),
            testTasks = complete.testTasks + ("smart-cache-core" to coreTasks),
            constraints = complete.constraints + ("smart-cache-valkey" to emptySet()),
            abiEnabled = complete.abiEnabled - "smart-cache-core",
            checkDeps = mapOf("smart-cache-jackson2" to setOf("checkKotlinAbi")),
        )
        val problems = scaffoldProblems(broken)
        assertTrue(problems.contains("smart-cache-core sin source set integrationTest"), problems.toString())
        assertTrue(problems.contains("smart-cache-core sin tarea integrationTest"), problems.toString())
        assertTrue(
            problems.contains("smart-cache-jackson2 sin compileOnly com.fasterxml.jackson.core:jackson-databind"),
            problems.toString(),
        )
        assertTrue(problems.contains("smart-cache-jackson2 sin org.junit:junit-bom en testImplementation"), problems.toString())
        assertTrue(
            problems.contains("smart-cache-opentelemetry sin org.junit.platform:junit-platform-launcher en testRuntimeOnly"),
            problems.toString(),
        )
        assertTrue(problems.contains("smart-cache-valkey sin constraint ${stdlibConstraint()} en implementation"), problems.toString())
        assertTrue(problems.contains("smart-cache-core sin abiValidation habilitada"), problems.toString())
        assertTrue(problems.contains("smart-cache-jackson2: checkKotlinAbi en check (solo tras T-R.1)"), problems.toString())
    }
}
