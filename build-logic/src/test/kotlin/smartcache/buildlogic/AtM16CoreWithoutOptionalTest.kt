// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// AT-M16 coreBuildsWithoutOptionalModules (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN M-9; ADR-007).
// El núcleo compila y pasa sus pruebas con los módulos opcionales fuera del build. La prueba copia el repo a un
// directorio temporal, deja en settings solo núcleo y testkit, y compila ahí. El negativo añade al núcleo una
// dependencia de un módulo opcional: el build de la copia debe fallar y nombrar el módulo.

private val OPTIONAL_MODULES = listOf("compression", "jackson2", "jackson3", "opentelemetry", "valkey", "kotlinx")
private val SKIPPED_DIRS = setOf(".git", ".gradle", ".codegraph", "build")

/** Primer módulo opcional que nombra un build script, o null si ninguno (comprobación estática de M-9). */
internal fun namesOptionalModule(script: String): String? =
    OPTIONAL_MODULES.firstOrNull { script.contains("smart-cache-$it") }

/** Copia el árbol de trabajo del repo (sin salidas de build ni metadatos de git) en [target]. */
internal fun copyRepoTo(target: File) {
    val root = repoRoot()
    root.walkTopDown()
        .onEnter { it == root || it.name !in SKIPPED_DIRS }
        .filter { it.isFile }
        .forEach { file ->
            val dest = File(target, file.relativeTo(root).path)
            dest.parentFile.mkdirs()
            file.copyTo(dest, overwrite = true)
        }
}

/** Deja en la copia solo núcleo y testkit (sin BOM, que referencia a los opcionales). */
internal fun keepOnlyCoreAndTestkit(copy: File) {
    val settings = File(copy, "settings.gradle.kts")
    val text = settings.readText()
    val replaced = Regex("""include\(\s*[\s\S]*?\n\)""").replace(text) {
        "include(\"smart-cache-core\", \"smart-cache-testkit\")"
    }
    settings.writeText(replaced)
}

@Tag("AT-M16")
class AtM16CoreWithoutOptionalTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun coreBuildsWithoutOptionalModules() {
        val copy = File(workDir, "core-only").apply { mkdirs() }
        copyRepoTo(copy)
        keepOnlyCoreAndTestkit(copy)

        // Estático: ni el núcleo ni el testkit nombran un módulo opcional en su build.
        for (module in listOf("smart-cache-core", "smart-cache-testkit")) {
            val script = File(copy, "$module/build.gradle.kts").readText()
            val named = namesOptionalModule(script)
            assertTrue(named == null, "$module nombra smart-cache-$named")
        }

        val result = GradleRunner.create()
            .withProjectDir(copy)
            .withArguments(":smart-cache-core:compileKotlin", ":smart-cache-core:test", ":smart-cache-testkit:compileKotlin")
            .withTestKitDir(testKitHome())
            .build()
        val compiled = result.task(":smart-cache-core:compileKotlin")?.outcome
        assertTrue(compiled == TaskOutcome.SUCCESS || compiled == TaskOutcome.UP_TO_DATE, "core no compila: $compiled")
        val tested = result.task(":smart-cache-core:test")?.outcome
        assertTrue(tested == TaskOutcome.SUCCESS || tested == TaskOutcome.NO_SOURCE, "core test falla: $tested")
    }

    // NEG de la comprobación estática: un build script que nombra un opcional se reporta; uno limpio no.
    @Test
    fun namesOptionalModule_neg() {
        assertEquals(null, namesOptionalModule("dependencies { api(project(\":smart-cache-core\")) }"))
        assertEquals("valkey", namesOptionalModule("dependencies { implementation(project(\":smart-cache-valkey\")) }"))
    }

    // NEG: el núcleo que depende de Valkey no construye sin el módulo: el build de la copia debe fallar y nombrarlo.
    @Test
    fun coreBuildsWithoutOptionalModules_neg() {
        val copy = File(workDir, "core-depends-on-valkey").apply { mkdirs() }
        copyRepoTo(copy)
        keepOnlyCoreAndTestkit(copy)
        File(copy, "smart-cache-core/build.gradle.kts").appendText(
            "\ndependencies {\n    implementation(project(\":smart-cache-valkey\"))\n}\n",
        )

        val result = GradleRunner.create()
            .withProjectDir(copy)
            .withArguments(":smart-cache-core:compileKotlin")
            .withTestKitDir(testKitHome())
            .buildAndFail()
        assertTrue(result.output.contains("smart-cache-valkey"), result.output.take(800))
    }
}
