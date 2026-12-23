// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Keeps the code of the README in step with code that compiles and runs. Every `kotlin` or `java` block of the README
 * follows a marker: `<!-- example: File.kt -->`, and then the block is that file of the `examples` directory without its
 * license header and its `package` line; or `<!-- install -->`, and then every version in it is the one of the build.
 */
class ReadmeTest {
    private class Block(
        val marker: String,
        val code: String,
    )

    // Tests run in the module directory.
    private val readme = File("../README.md").readText()

    private val sources: Map<String, File> =
        listOf("kotlin", "java")
            .flatMap { File("src/test/$it/io/github/edgar2701/smartcache/examples").listFiles().orEmpty().toList() }
            .filterNot { it.nameWithoutExtension.endsWith("Test") }
            .associateBy { it.name }

    private val blocks: List<Block> =
        FENCE.findAll(readme).map { Block(it.groupValues[1].trim(), it.groupValues[2].trimEnd()) }.toList()

    private fun codeOf(file: File): String =
        file
            .readLines()
            .filterNot { it.startsWith("// SPDX-License-Identifier") || it.startsWith("package ") }
            .joinToString("\n")
            .trim()

    // The coordinates the build publishes, given by the test task (from gradle.properties).
    private val group = publishedProperty("smartcache.group")
    private val version = publishedProperty("smartcache.version")

    private fun publishedProperty(name: String): String =
        requireNotNull(System.getProperty(name)) { "the test task does not pass $name" }

    @Test
    fun `every code block has a marker`() {
        val unmarked = blocks.filterNot { it.marker == INSTALL || it.marker.startsWith(EXAMPLE) }
        assertEquals(emptyList<String>(), unmarked.map { it.code.lines().first() })
    }

    @Test
    fun `every example is in the README, once, and is the same code`() {
        val shown = blocks.filter { it.marker.startsWith(EXAMPLE) }.map { it.marker.removePrefix(EXAMPLE) to it.code }
        assertTrue(sources.isNotEmpty(), "no example sources found")
        assertEquals(sources.keys.sorted(), shown.map { it.first }.sorted())
        for ((name, code) in shown) assertEquals(codeOf(sources.getValue(name)), code, name)
    }

    @Test
    fun `the install block uses the versions of the build and the coordinates of the library`() {
        val install = blocks.filter { it.marker == INSTALL }
        assertEquals(1, install.size)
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
        val central = "(https://central.sonatype.com/artifact/$group/smart-cache)"
        assertTrue(central in status, "the status does not link to $central")
    }

    @Test
    fun `the GLIDE dependency the README asks for has the version of the build`() {
        val catalog = File("../gradle/libs.versions.toml").readText()
        val version = Regex("""(?m)^valkey-glide = "([^"]+)"""").find(catalog)!!.groupValues[1]
        assertTrue("`io.valkey:valkey-glide:$version`" in readme)
    }

    private companion object {
        const val EXAMPLE = "example: "
        const val INSTALL = "install"

        /** A `kotlin` or `java` block, with the HTML comment on the line before it, if any. */
        val FENCE = Regex("""(?m)^(?:<!--(.*?)-->\n)?```(?:kotlin|java)\n([\s\S]*?)^```$""")
    }
}
