// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// R-28 (RISKS.md; PLAN T-0.6, paso 5): the core JAR built by this repository is consumed from a
// Kotlin 2.3 compiler, with the language and API level 2.3 that the build declares. A consumer
// compiled against the JAR must compile. The consumer is a temporary project (TestKit), not versioned.

/** Construye el JAR de smart-cache-core con el build raíz y devuelve su ruta. */
internal fun buildCoreJar(workDir: File): File {
    GradleRunner.create()
        .withProjectDir(repoRoot())
        .withArguments(":smart-cache-core:jar")
        .withTestKitDir(File(workDir, "testkit"))
        .build()
    return File(repoRoot(), "smart-cache-core/build/libs")
        .listFiles { f -> f.name.startsWith("smart-cache-core") && f.name.endsWith(".jar") && !f.name.contains("test-fixtures") }
        ?.singleOrNull()
        ?: error("no se encontró el JAR de smart-cache-core")
}

class ConsumerKotlin23Test {

    @TempDir
    lateinit var workDir: File

    @Test
    fun coreJar_compilesFromKotlin23Consumer() {
        val jar = buildCoreJar(workDir)
        val consumer = File(workDir, "consumer").apply { mkdirs() }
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
        File(consumer, "src/main/kotlin/Consume.kt").writeText("val consumedCoreScaffold: Any = CoreScaffold\n")

        val result = GradleRunner.create()
            .withProjectDir(consumer)
            .withArguments("compileKotlin")
            .withTestKitDir(File(workDir, "testkit"))
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlin")?.outcome, result.output)
        assertTrue(File(consumer, "build/classes/kotlin/main/ConsumeKt.class").isFile, "no se generó ConsumeKt.class")
    }
}
