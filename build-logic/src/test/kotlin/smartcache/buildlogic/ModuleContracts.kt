// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import java.io.DataInputStream
import java.io.File

// Shared rules for AT-M09 (bytecode level) and the repository checks. Pure functions, tested without Gradle.

/** The only module of the build. */
internal const val MODULE = "smart-cache"

/** Tests run with build-logic as working directory, so the root build is its parent. */
internal fun repoRoot(): File = File("..").canonicalFile

internal const val JAVA11_MAJOR = 55
internal const val JAVA17_MAJOR = 61

/** Compiled classes of the Kotlin JVM module, as Gradle writes them. */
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

/** Reason why the class files do not match Java 11, or null when they do. */
internal fun bytecodeMismatch(module: String, majors: Set<Int>): String? = when {
    majors.isEmpty() -> "$module: sin clases compiladas"
    majors != setOf(JAVA11_MAJOR) -> "$module: versiones $majors en lugar de $JAVA11_MAJOR"
    else -> null
}
