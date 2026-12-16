// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// AT-M04, AT-M07 y AT-M11 (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN M-7, M-8, M-9 y el núcleo sin frameworks).
// Miran los bytes de los .class de smart-cache-core: sin referencias a frameworks, a Valkey (Glide) ni a
// serialización de terceros. Cada clase lleva un único @Tag, según la regla 6 de TRACEABILITY.

/** Bytes de los .class de smart-cache-core, tras compilarlos con TestKit. */
internal fun coreClassBytes(): Map<String, ByteArray> {
    GradleRunner.create()
        .withProjectDir(repoRoot())
        .withArguments(":smart-cache-core:classes")
        .withTestKitDir(testKitHome())
        .build()
    val root = File(repoRoot(), "smart-cache-core/build/classes/kotlin/main")
    return root.walkTopDown()
        .filter { it.isFile && it.name.endsWith(".class") }
        .associate { file -> file.relativeTo(root).path to file.readBytes() }
}

@Tag("AT-M04")
class AtM04CoreFrameworkFreeTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun core_hasNoFrameworkReferences() {
        val classes = coreClassBytes()
        assertTrue(classes.isNotEmpty(), "no se leyeron clases del núcleo")
        assertEquals(emptyList<String>(), ModularityRules.forbiddenReferences(classes, ModularityRules.FRAMEWORK_PACKAGES))
    }

    // NEG: un .class sintético con una referencia a Vert.x se reporta.
    @Test
    fun core_hasNoFrameworkReferences_neg() {
        val fake = mapOf("Fake.class" to "io/vertx/core/Vertx".toByteArray())
        val problems = ModularityRules.forbiddenReferences(fake, ModularityRules.FRAMEWORK_PACKAGES)
        assertTrue(problems.any { it.contains("io/vertx") }, problems.toString())
    }
}

@Tag("AT-M07")
class AtM07CoreGlideFreeTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun core_hasNoGlideReferences() {
        val classes = coreClassBytes()
        assertTrue(classes.isNotEmpty(), "no se leyeron clases del núcleo")
        assertEquals(emptyList<String>(), ModularityRules.forbiddenReferences(classes, ModularityRules.GLIDE_MARKERS))
    }

    // NEG: un .class sintético con una referencia a Glide se reporta.
    @Test
    fun core_hasNoGlideReferences_neg() {
        val fake = mapOf("Fake.class" to "glide/api/BaseClient".toByteArray())
        val problems = ModularityRules.forbiddenReferences(fake, ModularityRules.GLIDE_MARKERS)
        assertTrue(problems.any { it.contains("glide/") }, problems.toString())
    }
}

@Tag("AT-M11")
class AtM11CoreSerializationFreeTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun core_hasNoKotlinxOrProtobufReferences() {
        val classes = coreClassBytes()
        assertTrue(classes.isNotEmpty(), "no se leyeron clases del núcleo")
        assertEquals(emptyList<String>(), ModularityRules.forbiddenReferences(classes, ModularityRules.SERIALIZATION_PACKAGES))
    }

    // NEG: un .class sintético con una referencia a kotlinx.serialization se reporta.
    @Test
    fun core_hasNoKotlinxOrProtobufReferences_neg() {
        val fake = mapOf("Fake.class" to "kotlinx/serialization/json/Json".toByteArray())
        val problems = ModularityRules.forbiddenReferences(fake, ModularityRules.SERIALIZATION_PACKAGES)
        assertTrue(problems.any { it.contains("kotlinx/serialization") }, problems.toString())
    }
}
