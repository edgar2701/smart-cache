// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

// AT-S01 noNativeJavaSerializationAnywhere (docs/plan/ACCEPTANCE-TESTS.md, §7; REQ-015; T-0.8b). Ningún .class de los
// JAR publicados referencia la serialización nativa de Java: el formato de valores no puede depender de ella.

private val SERIALIZATION_MODULES = listOf("core", "valkey", "jackson2", "jackson3", "kotlinx", "compression", "opentelemetry", "testkit")
private val NATIVE_SERIALIZATION_MARKERS = listOf("java/io/ObjectInputStream", "java/io/ObjectOutputStream", "java/beans/XMLDecoder")

/** Bytes de los .class de un JAR, por nombre de entrada. */
internal fun jarClassBytes(jar: File): Map<String, ByteArray> =
    JarFile(jar).use { file ->
        file.entries().asSequence()
            .filter { !it.isDirectory && it.name.endsWith(".class") }
            .associate { it.name to file.getInputStream(it).use { input -> input.readBytes() } }
    }

@Tag("AT-S01")
class AtS01NativeSerializationTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun noNativeJavaSerializationAnywhere() {
        GradleRunner.create()
            .withProjectDir(repoRoot())
            .withArguments(SERIALIZATION_MODULES.map { ":smart-cache-$it:jar" })
            .withTestKitDir(testKitHome())
            .build()

        val problems = mutableListOf<String>()
        for (module in SERIALIZATION_MODULES) {
            val jar = File(repoRoot(), "smart-cache-$module/build/libs/smart-cache-$module.jar")
            val classes = jarClassBytes(jar)
            // Guard: un JAR sin clases no prueba nada.
            assertTrue(classes.isNotEmpty(), "${jar.name}: no contiene clases")
            problems += ModularityRules.forbiddenReferences(classes, NATIVE_SERIALIZATION_MARKERS).map { "${jar.name}: $it" }
        }
        assertEquals(emptyList<String>(), problems)
    }

    // NEG: un JAR sintético con una referencia a ObjectInputStream hace fallar la comprobación.
    @Test
    fun noNativeJavaSerializationAnywhere_neg() {
        val jar = File(workDir, "serializes.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("io/github/edgar2701/smartcache/Leaky.class"))
            out.write("java/io/ObjectInputStream".toByteArray())
            out.closeEntry()
        }
        val problems = ModularityRules.forbiddenReferences(jarClassBytes(jar), NATIVE_SERIALIZATION_MARKERS)
        assertEquals(listOf("io/github/edgar2701/smartcache/Leaky.class referencia java/io/ObjectInputStream"), problems)
    }
}
