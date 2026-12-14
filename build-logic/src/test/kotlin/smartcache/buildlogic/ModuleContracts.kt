// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import java.io.DataInputStream
import java.io.File

// Shared rules for AT-M06 (BOM) and AT-M09 (bytecode level). Pure functions, tested without Gradle.

/** Published modules (PLAN §5, DM-9, DM-40). The BOM is not a module of this list. */
internal val PUBLISHED_MODULES: List<String> = listOf(
    "core", "valkey", "jackson2", "jackson3", "kotlinx", "compression", "opentelemetry", "testkit",
).map { "smart-cache-$it" }

internal const val BOM = "smart-cache-bom"

/** Tests run with build-logic as working directory, so the root build is its parent. */
internal fun repoRoot(): File = File("..").canonicalFile

/** Project names declared in a settings script: every quoted "smart-cache-*" string. */
internal fun includedProjects(settingsText: String): Set<String> =
    Regex("\"(smart-cache-[a-z0-9-]+)\"").findAll(settingsText).map { it.groupValues[1] }.toSet()

/** Projects constrained by the BOM: project(":smart-cache-x") in its build script. */
internal fun bomConstraints(bomText: String): Set<String> =
    Regex("project\\(\":(smart-cache-[a-z0-9-]+)\"\\)").findAll(bomText).map { it.groupValues[1] }.toSet()

/** Differences between the published list and the included and constrained projects. Empty when they match. */
internal fun bomMismatch(expected: Collection<String>, included: Set<String>, constrained: Set<String>): List<String> {
    val problems = mutableListOf<String>()
    expected.filter { it !in included }.forEach { problems += "$it no está en settings.gradle.kts" }
    expected.filter { it !in constrained }.forEach { problems += "$it no está en el BOM" }
    (included - expected.toSet() - BOM).forEach { problems += "$it está en settings.gradle.kts y no es un módulo publicado" }
    (constrained - expected.toSet()).forEach { problems += "$it está en el BOM y no es un módulo publicado" }
    return problems
}

internal const val JAVA11_MAJOR = 55
internal const val JAVA17_MAJOR = 61

/** Expected class-file major version (AT-M09): Java 11 everywhere except jackson3 (Java 17). */
internal fun expectedMajor(module: String): Int =
    if (module == "smart-cache-jackson3") JAVA17_MAJOR else JAVA11_MAJOR

/** Compiled classes of a Kotlin JVM module, as Gradle writes them. */
internal fun classDirOf(module: String): File = File(repoRoot(), "$module/build/classes/kotlin/main")

/** Class-file major versions found under dir. Empty when dir has no .class files. */
internal fun classMajors(dir: File): Set<Int> =
    dir.walkTopDown()
        .filter { it.isFile && it.extension == "class" }
        .map { file ->
            DataInputStream(file.inputStream().buffered()).use { input ->
                check(input.readInt() == 0xCAFEBABE.toInt()) { "${file.name} no es un class file" }
                input.readUnsignedShort() // minor version
                input.readUnsignedShort() // major version
            }
        }
        .toSet()

/** Reason why a module's class files do not match the expected level, or null when they match. */
internal fun bytecodeMismatch(module: String, majors: Set<Int>): String? = when {
    majors.isEmpty() -> "$module: sin clases compiladas"
    majors != setOf(expectedMajor(module)) -> "$module: versiones $majors en lugar de ${expectedMajor(module)}"
    else -> null
}
