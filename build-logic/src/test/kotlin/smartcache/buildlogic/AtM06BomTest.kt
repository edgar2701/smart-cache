// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File

// AT-M06 bom_listsEveryPublishedModule (docs/plan/ACCEPTANCE-TESTS.md, §7).
@Tag("AT-M06")
class AtM06BomTest {

    @Test
    fun bom_listsEveryPublishedModule() {
        val root = repoRoot()
        val included = includedProjects(File(root, "settings.gradle.kts").readText())
        val bom = File(root, "$BOM/build.gradle.kts")
        val constrained = if (bom.isFile) bomConstraints(bom.readText()) else emptySet()

        assertEquals(emptyList<String>(), bomMismatch(PUBLISHED_MODULES, included, constrained))
    }

    // NEG: a settings script without one published module, and a BOM with an extra project.
    @Test
    fun bom_neg_missingAndExtraAreReported() {
        val settings = PUBLISHED_MODULES.drop(1).joinToString("\n") { "\"$it\"" } + "\n\"smart-cache-extra\""
        val problems = bomMismatch(
            PUBLISHED_MODULES,
            includedProjects(settings),
            constrained = PUBLISHED_MODULES.toSet() + "smart-cache-extra",
        )

        assertTrue(problems.any { "smart-cache-core no está" in it }, problems.toString())
        assertTrue(problems.any { "smart-cache-extra" in it }, problems.toString())
    }
}
