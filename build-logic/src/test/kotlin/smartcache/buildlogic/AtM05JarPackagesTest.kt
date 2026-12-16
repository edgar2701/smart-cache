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

// AT-M05 jars_containOnlyOwnPackages (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN M-5). Cada JAR contiene solo clases
// bajo BASE_PKG y META-INF: sin terceros incluidos ni reubicados (sin shading). Los subpaquetes de BASE_PKG son propios.

private val JAR_MODULES = listOf("core", "valkey", "jackson2", "jackson3", "kotlinx", "compression", "opentelemetry", "testkit")

/** Ruta de BASE_PKG a partir del grupo definido una sola vez en gradle.properties (smartcache.group). */
internal fun basePackageGroupFromGradleProperties(): String =
    File(repoRoot(), "gradle.properties").readLines()
        .first { it.startsWith("smartcache.group=") }
        .substringAfter("=")
        .trim()

/** Entradas de un JAR, en el orden en que las guarda. */
internal fun jarEntryNames(jar: File): List<String> =
    JarFile(jar).use { file -> file.entries().asSequence().map { it.name }.toList() }

@Tag("AT-M05")
class AtM05JarPackagesTest {

    @TempDir
    lateinit var workDir: File

    @Test
    fun jars_containOnlyOwnPackages() {
        val args = JAR_MODULES.map { ":smart-cache-$it:jar" }
        GradleRunner.create()
            .withProjectDir(repoRoot())
            .withArguments(args)
            .withTestKitDir(testKitHome())
            .build()

        val basePath = ModularityRules.basePackagePath(basePackageGroupFromGradleProperties())
        val jars = JAR_MODULES.map { module ->
            // El JAR principal se llama smart-cache-<módulo>.jar (sin versión). El de test-fixtures se excluye por nombre.
            File(repoRoot(), "smart-cache-$module/build/libs/smart-cache-$module.jar").also {
                assertTrue(it.isFile, "no existe el JAR principal de $module: ${it.path}")
            }
        }
        // Guard: sin los ocho JAR, la comprobación pasaría vacía y no probaría nada.
        assertEquals(JAR_MODULES.size, jars.size)
        // Guard: cada JAR tiene que contener al menos una clase del paquete base; si no, la comprobación sería vacía.
        for (jar in jars) {
            assertTrue(
                jarEntryNames(jar).any { it.startsWith(basePath) && it.endsWith(".class") },
                "${jar.name}: ninguna clase bajo $basePath",
            )
        }
        val problems = jars.flatMap { jar -> ModularityRules.jarEntryViolations(jarEntryNames(jar), basePath).map { "${jar.name}: $it" } }
        assertEquals(emptyList<String>(), problems)
    }

    // NEG del nombre del paquete base: los guiones del grupo pasan a guiones bajos, tanto en el nombre como en la ruta.
    @Test
    fun basePackageNaming_neg() {
        assertEquals("io.github.ed_gar.smart_cache", ModularityRules.basePackageName("io.github.ed-gar.smart-cache"))
        assertEquals("io/github/ed_gar/smart_cache/", ModularityRules.basePackagePath("io.github.ed-gar.smart-cache"))
    }

    // NEG: un JAR con una clase ajena (org/foo/Bar.class) se reporta; la clase del paquete base no.
    @Test
    fun jars_containOnlyOwnPackages_neg() {
        val jar = File(workDir, "contaminated.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("io/github/edgar2701/smartcache/Ok.class")); out.closeEntry()
            out.putNextEntry(ZipEntry("org/foo/Bar.class")); out.closeEntry()
            out.putNextEntry(ZipEntry("META-INF/MANIFEST.MF")); out.closeEntry()
        }
        val basePath = ModularityRules.basePackagePath("io.github.edgar2701.smartcache")
        val problems = ModularityRules.jarEntryViolations(jarEntryNames(jar), basePath)
        assertEquals(listOf("org/foo/Bar.class"), problems)
        assertTrue(problems.none { it.contains("Ok.class") })
    }
}
