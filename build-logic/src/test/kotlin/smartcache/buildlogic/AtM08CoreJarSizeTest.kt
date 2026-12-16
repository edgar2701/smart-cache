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
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

// AT-M08 coreJarSize_mechanism (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN §6 y CORE_JAR_MAX_BYTES; T-0.8b). La tarea
// verifyCoreJarSize falla cuando el JAR del núcleo supera el límite. El límite real (CORE_JAR_MAX_BYTES) se fija en
// T-9.5: aquí solo se prueba el mecanismo con CORE_JAR_MAX_BYTES_MECHANISM_TEST.

@Tag("AT-M08")
class AtM08CoreJarSizeTest {

    @TempDir
    lateinit var workDir: File

    // Positivo: el JAR real del núcleo está por debajo del límite de prueba, y la tarea termina bien.
    @Test
    fun coreJarSize_mechanism() {
        val result = GradleRunner.create()
            .withProjectDir(repoRoot())
            .withArguments(":smart-cache-core:verifyCoreJarSize")
            .withTestKitDir(testKitHome())
            .build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":smart-cache-core:verifyCoreJarSize")?.outcome, result.output)
    }

    // NEG: un JAR sintético mayor que el límite de prueba hace fallar la tarea, y el mensaje nombra la tarea.
    @Test
    fun coreJarSize_mechanism_neg() {
        val oversized = File(workDir, "oversized.jar")
        JarOutputStream(oversized.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("filler.bin"))
            // Bytes aleatorios: ceros se comprimirían y el JAR quedaría por debajo del límite.
            val noise = ByteArray(ModularityRules.CORE_JAR_MAX_BYTES_MECHANISM_TEST.toInt() + 1024)
            java.util.Random(42).nextBytes(noise)
            out.write(noise)
            out.closeEntry()
        }
        assertTrue(oversized.length() > ModularityRules.CORE_JAR_MAX_BYTES_MECHANISM_TEST)

        val result = GradleRunner.create()
            .withProjectDir(repoRoot())
            .withArguments(":smart-cache-core:verifyCoreJarSize", "-PcoreJarToCheck=${oversized.absolutePath}")
            .withTestKitDir(testKitHome())
            .buildAndFail()
        assertTrue(result.output.contains("verifyCoreJarSize"), result.output.take(800))
    }
}
