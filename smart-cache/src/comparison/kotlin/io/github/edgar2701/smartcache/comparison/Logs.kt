// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.FileHandler
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogManager
import java.util.logging.LogRecord
import java.util.logging.SimpleFormatter

/** Fails if a warning was logged since [before]: what was measured was not a healthy Valkey. */
internal fun checkNoWarnings(
    before: Long,
    what: String,
) {
    check(Logs.warnings == before) { "$what: a warning was logged with a healthy Valkey; see the log file" }
}

/** Runs [block] and fails if it logged a warning, as an instance does when it enters outage mode. */
internal suspend fun <T> healthy(
    what: String,
    block: suspend () -> T,
): T {
    val before = Logs.warnings
    return block().also { checkNoWarnings(before, what) }
}

/**
 * Sends the log (`System.Logger` goes to java.util.logging) to a file instead of the console, where the lines of an
 * outage would hide the progress, and counts the warnings.
 */
internal object Logs {
    private val counted = AtomicLong()

    val warnings: Long get() = counted.get()

    fun redirectTo(file: File) {
        LogManager.getLogManager().reset()
        val root = LogManager.getLogManager().getLogger("")
        root.addHandler(FileHandler(file.path.replace("%", "%%")).apply { formatter = SimpleFormatter() })
        root.addHandler(
            object : Handler() {
                override fun publish(record: LogRecord) {
                    if (record.level.intValue() >= Level.WARNING.intValue()) counted.incrementAndGet()
                }

                override fun flush() {}

                override fun close() {}
            },
        )
    }
}
