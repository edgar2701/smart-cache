// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// AT-M02 thirdPartyLibrary_ownershipMatchesTable (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN M-1; ADR-007).
// Cada librería de integración aparece solo en el módulo que la posee (THIRD_PARTY_OWNER_BY_GROUP). Los grupos
// compartidos y las excepciones medidas (ADR-007) se permiten.

private val INTEGRATION_MODULES = listOf("core", "valkey", "jackson2", "jackson3", "kotlinx", "compression", "opentelemetry", "testkit")

/** Coordenadas group:name del compileClasspath de cada módulo publicado, leídas con una sola ejecución de Gradle. */
internal fun compileClasspathsByModule(): Map<String, List<String>> {
    val args = mutableListOf<String>()
    for (module in INTEGRATION_MODULES) {
        // Las dos configuraciones: una librería runtimeOnly en otro módulo también es propiedad (no solo compileOnly).
        args += listOf(":smart-cache-$module:dependencies", "--configuration", "compileClasspath")
        args += listOf(":smart-cache-$module:dependencies", "--configuration", "runtimeClasspath")
    }
    val output = GradleRunner.create()
        .withProjectDir(repoRoot())
        .withArguments(args)
        .withTestKitDir(testKitHome())
        .build()
        .output
    val byModule = linkedMapOf<String, MutableList<String>>()
    var current: String? = null
    for (line in output.lines()) {
        val header = Regex("""^(?:Project|Root project) '([^']+)'""").find(line)
        if (header != null) {
            current = header.groupValues[1].removePrefix(":")
            byModule.getOrPut(current) { mutableListOf() }
            continue
        }
        // Gradle imprime "g:n:versión" o "g:n -> versión" (cuando la versión la fija otro constraint): ambos casos.
        val coord = Regex("""--- ([\w.-]+):([\w.-]+)(?=:|\s|$)""").find(line)
        if (coord != null && current != null) {
            byModule.getValue(current).add("${coord.groupValues[1]}:${coord.groupValues[2]}")
        }
    }
    return byModule.mapValues { it.value.distinct() }
}

@Tag("AT-M02")
class AtM02OwnershipTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun thirdPartyLibrary_ownershipMatchesTable() {
        val byModule = compileClasspathsByModule()
        // Guard: sin los ocho módulos leídos, la comprobación pasaría vacía y no probaría nada.
        assertTrue(byModule.keys.containsAll(INTEGRATION_MODULES.map { "smart-cache-$it" }), byModule.keys.toString())
        // Guard: cada módulo tiene que haber leído al menos kotlin-stdlib; si no, la lectura falló en silencio.
        for (module in INTEGRATION_MODULES) {
            assertTrue(
                byModule.getValue("smart-cache-$module").contains("org.jetbrains.kotlin:kotlin-stdlib"),
                "smart-cache-$module: no se leyó kotlin-stdlib: ${byModule.getValue("smart-cache-$module")}",
            )
        }
        assertEquals(emptyList<String>(), ModularityRules.ownershipViolations(byModule))
    }

    // NEG: una librería de integración de Valkey en el núcleo se reporta con su dueño.
    @Test
    fun thirdPartyLibrary_ownershipMatchesTable_neg() {
        val problems = ModularityRules.ownershipViolations(
            mapOf("smart-cache-core" to listOf("io.valkey:valkey-glide:2.6.0")),
        )
        // El dueño tiene que resolverse: el mensaje dice "cuyo dueño es valkey", y no solo repite el nombre de grupo.
        assertTrue(
            problems.any { it.contains("smart-cache-core") && it.contains("io.valkey") && it.contains("cuyo dueño es valkey") },
            problems.toString(),
        )
    }

    // La clave más larga gana: con claves que se solapan, la más específica decide el dueño.
    @Test
    fun thirdPartyLibrary_longestKeyWins() {
        val table = mapOf("com.example" to "general", "com.example.sub" to "especifico")
        assertEquals("especifico", ModularityRules.ownerOf("com.example.sub:lib", table))
        assertEquals("general", ModularityRules.ownerOf("com.example.other:lib", table))
    }

    // La excepción medida (jackson-annotations en jackson3) pasa, y la misma coordenada en el núcleo falla.
    @Test
    fun thirdPartyLibrary_jackson3AnnotationsException_passesOnlyInJackson3() {
        val exempt = ModularityRules.ownershipViolations(
            mapOf("smart-cache-jackson3" to listOf("com.fasterxml.jackson.core:jackson-annotations")),
        )
        assertEquals(emptyList<String>(), exempt)

        val inCore = ModularityRules.ownershipViolations(
            mapOf("smart-cache-core" to listOf("com.fasterxml.jackson.core:jackson-annotations")),
        )
        assertTrue(inCore.any { it.contains("jackson-annotations") }, inCore.toString())
    }

    // NEG: la excepción medida de jackson3 es estrecha: jackson-databind de jackson2 en jackson3 sí falla.
    @Test
    fun thirdPartyLibrary_jackson3ExceptionIsNarrow_neg() {
        val problems = ModularityRules.ownershipViolations(
            mapOf("smart-cache-jackson3" to listOf("com.fasterxml.jackson.core:jackson-databind:2.21.9")),
        )
        assertTrue(problems.any { it.contains("jackson2") }, problems.toString())
    }
}
