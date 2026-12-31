// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Keeps the code of the README and of the pages it links to in step with code that compiles and runs. Every `kotlin` or
 * `java` block of them follows a marker: `<!-- example: File.kt -->`, and then the block is that file of an `examples` directory (of the tests,
 * or of the tests against Valkey) without its license header and its `package` line; or `<!-- install -->`, and then every version in it is the one of the build.
 */
class ReadmeTest {
    private class Block(
        val marker: String,
        val code: String,
    )

    // Tests run in the module directory.
    private val readme = File("../README.md").readText()

    /** The README and the pages it was split into. */
    private val pages =
        listOf(
            "README.md",
            "docs/cluster.md",
            "docs/permissions.md",
            "docs/comparison.md",
            "docs/values.md",
            "docs/blocking-code.md",
            "docs/valkey-down.md",
            "docs/logging.md",
            "docs/testing.md",
            "docs/examples.md",
        ).map { File("../$it") }

    // A missing page fails its own test; the others check the pages that are there.
    private val documents = pages.filter { it.isFile }

    private val sources: Map<String, File> =
        listOf("test/kotlin", "test/java", "valkeyTest/kotlin")
            .flatMap { File("src/$it/io/github/edgar2701/smartcache/examples").listFiles().orEmpty().toList() }
            .filterNot { it.nameWithoutExtension.endsWith("Test") }
            .associateBy { it.name }

    private val blocks: List<Block> = documents.flatMap { blocksOf(it.readText()) }

    private fun blocksOf(text: String): List<Block> =
        FENCE.findAll(text).map { Block(it.groupValues[1].trim(), it.groupValues[2].trimEnd()) }.toList()

    private fun codeOf(file: File): String =
        file
            .readLines()
            .filterNot { it.startsWith("// SPDX-License-Identifier") || it.startsWith("package ") }
            .joinToString("\n")
            .trim()

    // The coordinates the build publishes, given by the test task (from gradle.properties).
    private val group = publishedProperty("smartcache.group")
    private val version = publishedProperty("smartcache.version")

    private fun publishedProperty(name: String): String = requireNotNull(System.getProperty(name)) { "the test task does not pass $name" }

    @Test
    fun `the README and its pages exist`() {
        assertEquals(emptyList<String>(), pages.filterNot { it.isFile }.map { it.name })
    }

    @Test
    fun `the README is short enough to be read whole`() {
        val lines = File("../README.md").readLines().size
        assertTrue(lines <= MAX_README_LINES, "README.md has $lines lines, more than $MAX_README_LINES")
    }

    @Test
    fun `every code block has a marker`() {
        val unmarked = blocks.filterNot { it.marker == INSTALL || it.marker.startsWith(EXAMPLE) }
        assertEquals(emptyList<String>(), unmarked.map { it.code.lines().first() })
    }

    @Test
    fun `every example is in the README or its pages, once, and is the same code`() {
        val shown = blocks.filter { it.marker.startsWith(EXAMPLE) }.map { it.marker.removePrefix(EXAMPLE) to it.code }
        assertTrue(sources.isNotEmpty(), "no example sources found")
        assertEquals(sources.keys.sorted(), shown.map { it.first }.sorted())
        for ((name, code) in shown) assertEquals(codeOf(sources.getValue(name)), code, name)
    }

    @Test
    fun `the install block uses the versions of the build and the coordinates of the library`() {
        val install = blocksOf(readme).filter { it.marker == INSTALL }
        assertEquals(1, install.size)
        assertEquals(1, blocks.count { it.marker == INSTALL }, "only the README has an install block")
        val catalog = File("../gradle/libs.versions.toml").readText()

        fun version(name: String): String = Regex("""(?m)^$name = "([^"]+)"""").find(catalog)!!.groupValues[1]
        val code = install.single().code
        for (line in listOf(
            "kotlin(\"plugin.serialization\") version \"${version("kotlin")}\"",
            "\"$group:smart-cache:$version\"",
            "\"org.jetbrains.kotlinx:kotlinx-coroutines-core:${version("kotlinx-coroutines")}\"",
            "\"org.jetbrains.kotlinx:kotlinx-serialization-protobuf:${version("kotlinx-serialization")}\"",
        )) {
            assertTrue(line in code, "the install block lacks $line")
        }
    }

    @Test
    fun `the status names the version and where to see whether it is published`() {
        val status = readme.substringAfter("\n## Status\n").substringBefore("\n## ")
        assertTrue("**$version**" in status, "the status does not name $version")
        val central = "central.sonatype.com/artifact/$group/smart-cache)"
        assertTrue(central in status, "the status does not link to $central")
    }

    @Test
    fun `the README names the GLIDE version of the build and does not ask to declare the dependency`() {
        val catalog = File("../gradle/libs.versions.toml").readText()
        val version = Regex("""(?m)^valkey-glide = "([^"]+)"""").find(catalog)!!.groupValues[1]
        val tested = Regex("""The tests run against Valkey [\d.]+ with GLIDE (\d+(?:\.\d+)*)""").findAll(readme)
        assertEquals(listOf(version), tested.map { it.groupValues[1] }.toList(), "the GLIDE version the tests run with")
        val asking =
            documents.flatMap { document ->
                val text = document.readText()
                listOf("io.valkey:valkey-glide", "glide.api.logging").filter { it in text }.map { "${document.name}: $it" }
            }
        assertEquals(emptyList<String>(), asking)
    }

    /** Also the links of the pages back to the README, and those to a heading of either. */
    @Test
    fun `every relative link of the README and its pages leads to a file and a heading that exist`() {
        val others =
            listOf(
                "CONTRIBUTING.md",
                "SECURITY.md",
                "CHANGELOG.md",
                "docs/publishing.md",
                "docs/performance.md",
            ).map { File("../$it") }
        val broken =
            (documents + others).flatMap { document ->
                LINK
                    .findAll(document.readText())
                    .map { it.groupValues[1] }
                    .filterNot { it.startsWith("https://") || it.startsWith("mailto:") }
                    .filterNot { link ->
                        val path = link.substringBefore('#')
                        val target = if (path.isEmpty()) document else File(document.parentFile, path)
                        target.exists() && ('#' !in link || link.substringAfter('#') in anchorsOf(target))
                    }.map { "${document.name}: $it" }
                    .toList()
            }
        assertEquals(emptyList<String>(), broken)
    }

    /** The anchors GitHub gives to the headings of [document]; lines of code blocks are not headings. */
    private fun anchorsOf(document: File): Set<String> =
        document
            .readText()
            .replace(ANY_FENCE, "")
            .lines()
            .filter { it.startsWith("#") }
            .map { line ->
                line
                    .trimStart('#')
                    .trim()
                    .lowercase()
                    .filter { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }
                    .replace(' ', '-')
            }.toSet()

    private companion object {
        const val EXAMPLE = "example: "
        const val INSTALL = "install"
        const val MAX_README_LINES = 360

        val LINK = Regex("""\]\(([^)\s]+)\)""")
        val ANY_FENCE = Regex("""(?m)^```[\s\S]*?^```$""")

        /** A `kotlin` or `java` block, with the HTML comment on the line before it, if any. */
        val FENCE = Regex("""(?m)^(?:<!--(.*?)-->\n)?```(?:kotlin|java)\n([\s\S]*?)^```$""")
    }
}
