// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// AT-M12 dependencyScopeOfApiModules (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN M-3, DM-16). En T-0.8b solo se prueba
// el negativo. Valkey, kotlinx y compression todavía no declaran sus librerías de terceros: un positivo ahora pasaría
// vacío. El positivo se activa al declarar cada dependencia (valkey → Glide api; kotlinx → json y protobuf api;
// compression → lz4 implementation) y se re-ejecuta al añadir cada módulo (PLAN §11.1).

@Tag("AT-M12")
class AtM12PomScopeTest {

    // NEG: una librería de serialización en kotlinx con alcance runtime (en vez de api) falla.
    @Test
    fun dependencyScopeOfApiModules_neg_kotlinxSerializationNotApi() {
        val pom = pomWith("org.jetbrains.kotlinx", "kotlinx-serialization-json", scope = "runtime", version = "1.11.0")
        val problems = PomRules.scopeViolations(
            "smart-cache-kotlinx.pom",
            PomRules.dependencies(pom),
            PomRules.EXPECTED_SCOPES_BY_MODULE.getValue("kotlinx"),
        )
        assertTrue(problems.any { it.contains("kotlinx-serialization-json") && it.contains("runtime") }, problems.toString())
    }

    // NEG: una librería de serialización en kotlinx con alcance provided (en vez de api) falla.
    @Test
    fun dependencyScopeOfApiModules_neg_kotlinxSerializationProvidedNotApi() {
        val pom = pomWith("org.jetbrains.kotlinx", "kotlinx-serialization-json", scope = "provided", version = "1.11.0")
        val problems = PomRules.scopeViolations(
            "smart-cache-kotlinx.pom",
            PomRules.dependencies(pom),
            PomRules.EXPECTED_SCOPES_BY_MODULE.getValue("kotlinx"),
        )
        assertTrue(problems.any { it.contains("kotlinx-serialization-json") && it.contains("provided") }, problems.toString())
    }

    // NEG: compression declara lz4 con alcance compile (es decir, como api) cuando debe ser implementation (runtime).
    @Test
    fun dependencyScopeOfApiModules_neg_kotlinxSerializationNotApi() {
        val pom = pomWith("org.jetbrains.kotlinx", "kotlinx-serialization-json", scope = "runtime", version = "1.11.0")
        val problems = PomRules.scopeViolations(
            "smart-cache-kotlinx.pom",
            PomRules.dependencies(pom),
            PomRules.EXPECTED_SCOPES_BY_MODULE.getValue("kotlinx"),
        )
        assertTrue(problems.any { it.contains("kotlinx-serialization-json") && it.contains("runtime") }, problems.toString())
    }

    // NEG: compression declara lz4 con alcance compile (es decir, como api) cuando debe ser implementation (runtime).
    @Test
    fun dependencyScopeOfApiModules_neg_compressionLeaksToApi() {
        val pom = pomWith("at.yawk.lz4", "lz4-java", scope = "compile", version = "1.15.0")
        val problems = PomRules.scopeViolations(
            "smart-cache-compression.pom",
            PomRules.dependencies(pom),
            PomRules.EXPECTED_SCOPES_BY_MODULE.getValue("compression"),
        )
        assertTrue(problems.any { it.contains("lz4-java") && it.contains("compile") }, problems.toString())
    }

    private fun pomWith(group: String, artifact: String, scope: String, version: String): String =
        """
        <project>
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
