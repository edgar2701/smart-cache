// SPDX-License-Identifier: Apache-2.0
// RED-test verification for the root project (PLAN §9.3; PLAN T-0.7): cleanRedResults, verifyRedIsRed and
// verifyNoRedLeft. Applied by the root build only. The rules live in smartcache.buildlogic (RedTagVerifier,
// RedScan, PlanDependencies); this script reads the sources, the plan documents and the JUnit reports.

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.w3c.dom.Element
import smartcache.buildlogic.PlanDependencies
import smartcache.buildlogic.RedOutcome
import smartcache.buildlogic.RedResult
import smartcache.buildlogic.RedScan
import smartcache.buildlogic.RedTagVerifier

val redTaskNames = listOf("testRed", "integrationTestRed", "acceptanceTestRed")
val redSourceSets = listOf("test", "integrationTest", "acceptanceTest")

/** Métodos con @Tag("RED") de un proyecto, con la ruta relativa del archivo que los contiene. */
fun redMethodsOf(project: Project): List<Pair<String, String>> =
    redSourceSets.flatMap { set ->
        project.fileTree("src/$set") { include("**/*.kt", "**/*.java") }.files.flatMap { file ->
            RedScan.redMethodNames(file.readText()).map { it to project.relativePath(file) }
        }
    }

/** Un caso de un informe JUnit: nombre del método, si falló y el texto del fallo. */
data class ReportCase(val method: String, val failed: Boolean, val failureText: String)

fun reportCasesOf(report: File): List<ReportCase> {
    val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(report)
        .getElementsByTagName("testcase")
    return (0 until nodes.length).map { index ->
        val testcase = nodes.item(index) as Element
        val failure = (testcase.getElementsByTagName("failure").item(0)
            ?: testcase.getElementsByTagName("error").item(0)) as Element?
        ReportCase(
            method = testcase.getAttribute("name").substringBefore("("),
            failed = failure != null,
            failureText = failure?.let { it.getAttribute("message") + "\n" + it.textContent }.orEmpty(),
        )
    }
}

val cleanRedResults = tasks.register<Delete>("cleanRedResults") {
    group = "verification"
    description = "Borra los informes de las tareas *Red antes de verificarlas (PLAN §9.3)."
    delete(rootProject.allprojects.map { it.layout.buildDirectory.dir("test-results") })
}

// The *Red tasks read the reports that cleanRedResults removes, so they run after it.
subprojects {
    tasks.matching { it.name in redTaskNames }.configureEach {
        mustRunAfter(cleanRedResults)
    }
}

tasks.register("verifyRedIsRed") {
    group = "verification"
    description = "Comprueba que cada prueba RED falla por su TODO de la dueña o de su cierre (PLAN §9.3)."
    dependsOn(cleanRedResults)
    dependsOn(provider {
        subprojects.flatMap { project ->
            redTaskNames.filter { project.tasks.findByName(it) != null }.map { project.tasks.named(it) }
        }
    })
    doLast {
        val problems = mutableListOf<String>()
        val owners = RedScan.acceptanceOwners(file("docs/plan/ACCEPTANCE-TESTS.md").readLines())
        val deps = PlanDependencies.parse(file("PLAN.md").readLines())
        val cases = subprojects.flatMap { project ->
            redTaskNames.flatMap { taskName ->
                project.layout.buildDirectory.dir("test-results/$taskName").get().asFile
                    .listFiles { f -> f.name.endsWith(".xml") }.orEmpty().toList()
            }
        }.flatMap { reportCasesOf(it) }.associateBy { it.method }

        val results = mutableListOf<RedResult>()
        for (project in subprojects) {
            for ((method, path) in redMethodsOf(project)) {
                val id = RedScan.idForMethod(method, owners.keys)
                if (id == null) {
                    problems += "$method ($path): método RED sin ID en ACCEPTANCE-TESTS"
                    continue
                }
                val owner = owners.getValue(id)
                val case = cases[method]
                results += when {
                    case == null -> RedResult(id, owner, RedOutcome.MISSING)
                    !case.failed -> RedResult(id, owner, RedOutcome.PASSED)
                    else -> {
                        val causes = RedScan.causesOf(case.failureText)
                        RedResult(id, owner, RedOutcome.FAILED, causes, RedScan.isTimeout(causes))
                    }
                }
            }
        }
        problems += RedTagVerifier.problems(results) { owner -> PlanDependencies.closure(deps, owner) }
        if (problems.isNotEmpty()) {
            throw GradleException("verifyRedIsRed: ${problems.size} problema(s)\n" + problems.joinToString("\n"))
        }
        logger.lifecycle("verifyRedIsRed: ${results.size} pruebas RED, 0 problemas")
    }
}

tasks.register("verifyNoRedLeft") {
    group = "verification"
    description = "Falla si queda cualquier prueba con @Tag(\"RED\") (PLAN §9.3)."
    doLast {
        val left = subprojects.flatMap { redMethodsOf(it) }.map { (method, path) -> "$method ($path)" }
        val problems = RedTagVerifier.noRedLeft(left)
        if (problems.isNotEmpty()) throw GradleException(problems.joinToString("\n"))
        logger.lifecycle("verifyNoRedLeft: ninguna prueba RED")
    }
}
