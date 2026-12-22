// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.io.path.createTempDirectory

// AT-M09 bytecodeLevel: the classes of the module are Java 11 bytecode. It reads build/classes/kotlin/main, and the
// `test` task of build-logic compiles them first (compileModuleForBytecodeTest), so it needs no earlier step.
@Tag("AT-M09")
class AtM09BytecodeTest {

    @Test
    fun bytecodeLevel() {
        assertNull(bytecodeMismatch(MODULE, classMajors(classDirOf(MODULE))))
    }

    // NEG: a class file of Java 17, a mix of levels, and a module with no class files at all.
    @Test
    fun bytecodeLevel_neg() {
        val dir = createTempDirectory("at-m09").toFile()
        File(dir, "A.class").writeBytes(classHeader(JAVA11_MAJOR))

        assertNull(bytecodeMismatch(MODULE, classMajors(dir)))
        assertNotNull(bytecodeMismatch(MODULE, setOf(JAVA17_MAJOR)))
        assertNotNull(bytecodeMismatch(MODULE, setOf(JAVA11_MAJOR, JAVA17_MAJOR)))
        assertNotNull(bytecodeMismatch(MODULE, emptySet()))
    }

    // Class file header: magic 0xCAFEBABE, minor 0, major version.
    private fun classHeader(major: Int): ByteArray =
        byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0, 0, 0, major.toByte())
}
