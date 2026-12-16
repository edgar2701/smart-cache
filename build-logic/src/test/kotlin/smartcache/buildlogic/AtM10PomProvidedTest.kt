// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// AT-M10 thirdPartyDependencies_areProvidedInPublishedPom (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN M-3, D-24).
// En T-0.8b solo se prueba el negativo: el POM generado no existe hasta que maven-publish llegue en T-11.1
// (ADR-010). El positivo, con los POM reales de jackson2, jackson3 y opentelemetry, se activa entonces y se
// re-ejecuta al añadir cada módulo (PLAN §11.1). No cuenta como cubierto mientras no exista.

@Tag("AT-M10")
class AtM10PomProvidedTest {

    // NEG: una dependencia de Jackson con alcance compile en vez de provided se reporta.
    @Test
    fun thirdPartyDependencies_areProvidedInPublishedPom_neg_scope() {
        val pom = pomWith("com.fasterxml.jackson.core", "jackson-databind", scope = "compile", version = "2.21.9")
        val problems = PomRules.scopeViolations(
            "smart-cache-jackson2.pom",
            PomRules.dependencies(pom),
            mapOf("com.fasterxml.jackson.core:jackson-databind" to "provided"),
        )
        assertTrue(problems.any { it.contains("jackson-databind") && it.contains("compile") }, problems.toString())
    }

    // NEG: una versión por debajo de la mínima (DM-13) se reporta; la mínima exacta pasa.
    @Test
    fun thirdPartyDependencies_areProvidedInPublishedPom_neg_minimumVersion() {
        val below = PomRules.dependencies(pomWith("tools.jackson.core", "jackson-databind", scope = "provided", version = "3.0.9"))
        val problems = PomRules.minimumVersionViolations(
            "smart-cache-jackson3.pom", below, mapOf("tools.jackson.core:jackson-databind" to "3.1"),
        )
        assertTrue(problems.any { it.contains("3.0.9") && it.contains("3.1") }, problems.toString())

        val exact = PomRules.dependencies(pomWith("tools.jackson.core", "jackson-databind", scope = "provided", version = "3.1"))
        assertTrue(
            PomRules.minimumVersionViolations("smart-cache-jackson3.pom", exact, mapOf("tools.jackson.core:jackson-databind" to "3.1")).isEmpty(),
        )
    }

    // NEG: si el POM de opentelemetry no declara su librería, la comprobación lo reporta como falta.
    @Test
    fun thirdPartyDependencies_areProvidedInPublishedPom_neg_missing() {
        val problems = PomRules.scopeViolations(
            "smart-cache-opentelemetry.pom",
            PomRules.dependencies(pomWith("io.opentelemetry", "opentelemetry-sdk", scope = "provided", version = "1.40.0")),
            mapOf("io.opentelemetry:opentelemetry-api" to "provided"),
        )
        assertTrue(problems.any { it.contains("falta io.opentelemetry:opentelemetry-api") }, problems.toString())
    }

    // NEG: la constante de versiones mínimas es la del plan (DM-13); si alguien la cambia, la prueba falla.
    @Test
    fun thirdPartyDependencies_minimumConstantsMatchPlan_neg() {
        assertEquals(
            mapOf(
                "jackson2" to mapOf("com.fasterxml.jackson.core:jackson-databind" to "2.21"),
                "jackson3" to mapOf("tools.jackson.core:jackson-databind" to "3.1"),
                "opentelemetry" to mapOf("io.opentelemetry:opentelemetry-api" to "1.40"),
            ),
            PomRules.PROVIDED_MINIMUM_BY_MODULE,
        )
    }

    // NEG: cada librería de la constante, declarada por debajo de su mínima, se reporta. Así la constante se ejerce de
    // verdad: sin ella no habría nada que comparar.
    @Test
    fun thirdPartyDependencies_everyConstantIsEnforced_neg() {
        for ((module, minimums) in PomRules.PROVIDED_MINIMUM_BY_MODULE) {
            for ((coordinate, minimum) in minimums) {
                val (group, artifact) = coordinate.split(":")
                val deps = PomRules.dependencies(pomWith(group, artifact, scope = "provided", version = "0.1"))
                val problems = PomRules.minimumVersionViolations("smart-cache-$module.pom", deps, minimums)
                assertTrue(problems.any { it.contains(coordinate) && it.contains("0.1") && it.contains(minimum) }, "$module: $problems")
            }
        }
    }

    // NEG: solo cuentan las dependencias directas. Una de dependencyManagement o de un profile no es la del artefacto.
    @Test
    fun pomDependencies_onlyDirectDependencies_neg() {
        val pom = """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <dependencyManagement><dependencies>
                <dependency><groupId>com.fasterxml.jackson.core</groupId><artifactId>jackson-databind</artifactId>
                  <version>2.21.9</version><scope>compile</scope></dependency>
              </dependencies></dependencyManagement>
              <dependencies>
                <dependency><groupId>com.fasterxml.jackson.core</groupId><artifactId>jackson-databind</artifactId>
                  <version>2.21.9</version><scope>provided</scope></dependency>
              </dependencies>
              <profiles><profile><dependencies>
                <dependency><groupId>com.fasterxml.jackson.core</groupId><artifactId>jackson-annotations</artifactId>
                  <version>2.21.2</version><scope>compile</scope></dependency>
              </dependencies></profile></profiles>
            </project>
        """.trimIndent()
        val deps = PomRules.dependencies(pom)
        assertEquals(listOf(PomRules.PomDependency("com.fasterxml.jackson.core:jackson-databind", "provided", "2.21.9")), deps)
    }

    private fun pomWith(group: String, artifact: String, scope: String, version: String): String =
        """
        <project xmlns="http://maven.apache.org/POM/4.0.0">
          <modelVersion>4.0.0</modelVersion>
          <dependencies>
            <dependency>
              <groupId>$group</groupId>
              <artifactId>$artifact</artifactId>
              <version>$version</version>
              <scope>$scope</scope>
            </dependency>
          </dependencies>
        </project>
        """.trimIndent()
}
