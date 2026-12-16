// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// AT-M15 coreJarConsumedFromKotlin23 (docs/plan/ACCEPTANCE-TESTS.md, §7; REQ-022). R-28 (RISKS.md; PLAN T-0.6,
// paso 5): the core JAR built by this repository is consumed from a Kotlin 2.3 compiler, with the language and
// API level 2.3 that the build declares. The consumer is a temporary project (TestKit), not versioned.

/** Construye el JAR de smart-cache-core con el build raíz y devuelve su ruta. */
internal fun buildCoreJar(): File {
    GradleRunner.create()
        .withProjectDir(repoRoot())
        .withArguments(":smart-cache-core:jar")
        .withTestKitDir(testKitHome())
        .build()
    return File(repoRoot(), "smart-cache-core/build/libs")
        .listFiles { f -> f.name.startsWith("smart-cache-core") && f.name.endsWith(".jar") && !f.name.contains("test-fixtures") }
        ?.singleOrNull()
        ?: error("no se encontró el JAR de smart-cache-core")
}

/** Compila [source] en un proyecto consumidor temporal con Kotlin 2.3 contra [jar]. */
internal fun compileConsumer(workDir: File, name: String, jar: File, source: String, expectFailure: Boolean): Pair<File, BuildResult> {
    val consumer = File(workDir, name).apply { mkdirs() }
    File(consumer, "settings.gradle.kts").writeText("rootProject.name = \"consumer\"\n")
    File(consumer, "build.gradle.kts").writeText(
        """
        plugins {
            kotlin("jvm") version "${catalogVersion("kotlin")}"
        }
        kotlin {
            jvmToolchain(21)
            compilerOptions {
                languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_3)
                apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_3)
            }
        }
        repositories {
            mavenCentral()
        }
        dependencies {
            implementation(files("${jar.invariantSeparatorsPath}"))
        }
        """.trimIndent(),
    )
    File(consumer, "src/main/kotlin").mkdirs()
    File(consumer, "src/main/kotlin/Consume.kt").writeText(source)

    val runner = GradleRunner.create()
        .withProjectDir(consumer)
        .withArguments("compileKotlin")
        .withTestKitDir(testKitHome())
    val result = if (expectFailure) runner.buildAndFail() else runner.build()
    return consumer to result
}

@Tag("AT-M15")
class ConsumerKotlin23Test {

    @TempDir
    lateinit var workDir: File

    @Test
    fun coreJar_compilesFromKotlin23Consumer() {
        val jar = buildCoreJar()
        val (consumer, result) = compileConsumer(
            workDir, "consumer", jar, "import io.github.edgar2701.smartcache.CoreScaffold\nval consumedCoreScaffold: Any = CoreScaffold\n", expectFailure = false,
        )

        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlin")?.outcome, result.output)
        assertTrue(File(consumer, "build/classes/kotlin/main/ConsumeKt.class").isFile, "no se generó ConsumeKt.class")
    }

    // NEG: a consumer that names a symbol the JAR does not have must not compile.
    @Test
    fun coreJar_compilesFromKotlin23Consumer_neg() {
        val jar = buildCoreJar()
        val (_, result) = compileConsumer(
            workDir, "consumer-neg", jar, "val missing: Any = NoSuchSmartCacheSymbol\n", expectFailure = true,
        )

        assertEquals(TaskOutcome.FAILED, result.task(":compileKotlin")?.outcome, result.output)
        assertTrue(result.output.contains("Unresolved reference"), result.output)
    }
}
