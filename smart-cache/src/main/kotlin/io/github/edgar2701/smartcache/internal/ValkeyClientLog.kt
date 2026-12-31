// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.logging.Logger
import java.io.File
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.Paths

// The only file that touches GLIDE's logger, so that `local` loads no GLIDE class.

/** Sets the native log of GLIDE: to standard output, or to the file [fileName] if there is one. */
internal fun setGlideLog(
    level: System.Logger.Level,
    fileName: String?,
) {
    require(level in ACCEPTED_LEVELS) { "The level of the Valkey client log must be OFF, ERROR, WARNING or INFO" }
    val file = fileName?.let(::logFilePath)
    // With OFF nothing is written, so the file is not used.
    if (file != null && level != System.Logger.Level.OFF) checkWritable(file)
    val glideLevel =
        when (level) {
            System.Logger.Level.OFF -> Logger.Level.OFF
            System.Logger.Level.ERROR -> Logger.Level.ERROR
            System.Logger.Level.WARNING -> Logger.Level.WARN
            else -> Logger.Level.INFO
        }
    if (fileName == null) Logger.setLoggerConfig(glideLevel) else Logger.setLoggerConfig(glideLevel, fileName)
}

private fun logFilePath(fileName: String): Path {
    require(fileName.isNotBlank() && !fileName.endsWith('/') && !fileName.endsWith(File.separatorChar)) {
        "The name of the log file must not be blank or end in a separator"
    }
    return try {
        Paths.get(fileName)
    } catch (_: InvalidPathException) {
        // Without the cause: it holds the name.
        throw IllegalArgumentException("The name of the log file is not a valid path")
    }
}

/**
 * Throws if GLIDE could not create [file] where it will: with a file that it cannot create, it ends the whole process
 * when it writes its first line.
 */
private fun checkWritable(file: Path) {
    try {
        // As GLIDE resolves it: under GLIDE_LOG_DIR or, if unset or blank, `glide-logs`, unless the name is absolute.
        val base = System.getenv("GLIDE_LOG_DIR")?.takeUnless { it.all(Char::isRustWhitespace) } ?: "glide-logs"
        val target = Paths.get(base).resolve(file).toAbsolutePath()
        val directory = target.parent
        // Asked first: createDirectories refuses a symbolic link to a directory.
        if (!Files.isDirectory(directory)) Files.createDirectories(directory)
        // Longer than the file of GLIDE, `<name>.<date and hour>`, so a name that is too long fails here.
        Files.delete(Files.createTempFile(directory, "${target.fileName}.", ".check"))
    } catch (failure: Exception) {
        // Only the class name: the message and the failure itself hold the path.
        throw IllegalArgumentException("Cannot create the log file: ${failure.javaClass.simpleName}")
    }
}

// Blank for GLIDE is Rust's White_Space, which is not Kotlin's isWhitespace.
private fun Char.isRustWhitespace() = Character.isSpaceChar(this) || this in '\t'..'\r' || this == '\u0085'

private val ACCEPTED_LEVELS =
    setOf(System.Logger.Level.OFF, System.Logger.Level.ERROR, System.Logger.Level.WARNING, System.Logger.Level.INFO)
