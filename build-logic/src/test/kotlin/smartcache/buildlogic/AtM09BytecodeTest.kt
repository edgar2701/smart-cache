// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.io.path.createTempDirectory

// AT-M09 bytecodeLevelPerModule (docs/plan/ACCEPTANCE-TESTS.md, §7).
@Tag("AT-M09")
class AtM09BytecodeTest {

    @Test
    fun bytecodeLevelPerModule() {
        val problems = PUBLISHED_MODULES.mapNotNull { module ->
            bytecodeMismatch(module, classMajors(classDirOf(module)))
        }

        assertEquals(emptyList<String>(), problems)
    }

    // NEG: a class file of Java 11 in a module that must be Java 17, a Java 17 file in a Java 11
    // module, and a module with no class files at all.
    @Test
    fun bytecodeLevelPerModule_neg() {
        val dir = createTempDirectory("at-m09").toFile()
        File(dir, "A.class").writeBytes(classHeader(JAVA11_MAJOR))

        assertNull(bytecodeMismatch("smart-cache-core", classMajors(dir)))
        assertNotNull(bytecodeMismatch("smart-cache-jackson3", classMajors(dir)))
        assertNotNull(bytecodeMismatch("smart-cache-core", setOf(JAVA17_MAJOR)))
        assertNotNull(bytecodeMismatch("smart-cache-core", emptySet()))
    }

    // Class file header: magic 0xCAFEBABE, minor 0, major version.
    private fun classHeader(major: Int): ByteArray =
        byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0, 0, 0, major.toByte())
}
