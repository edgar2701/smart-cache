// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import com.github.benmanes.caffeine.cache.Ticker
import kotlin.time.Duration.Companion.minutes

/** The orders of a load that Valkey can refuse, with the text of their line. */
internal enum class RefusedOperation(
    val text: String,
) {
    READ("Reading from Valkey failed, the source of truth is used"),
    STORE("Storing the loaded value in Valkey failed"),
}

/**
 * The warnings of the refusals that the loads of one cache get, which may be permanent (§3.1): at most one line per minute
 * for each operation and class name. The next line says how many were omitted. Thread-safe.
 */
internal class RefusalWarnings(
    private val ticker: Ticker,
    private val logger: System.Logger,
) {
    private class Line(
        var loggedAt: Long,
    ) {
        var omitted = 0L
    }

    private val lines = HashMap<Pair<RefusedOperation, String>, Line>()

    /** [reason] is a class name: it never holds a key, a value or a password. */
    fun warn(
        operation: RefusedOperation,
        reason: String,
    ) {
        val omitted =
            synchronized(lines) {
                val now = ticker.read()
                val line = lines[operation to reason]
                if (line == null) {
                    lines[operation to reason] = Line(now)
                    0L
                } else if (now - line.loggedAt < INTERVAL_NANOS) {
                    line.omitted++
                    return
                } else {
                    line.loggedAt = now
                    line.omitted.also { line.omitted = 0 }
                }
            }
        val suffix = if (omitted == 0L) "" else " ($omitted more like this were not logged)"
        logger.log(System.Logger.Level.WARNING, "${operation.text}: $reason$suffix")
    }

    private companion object {
        val INTERVAL_NANOS = 1.minutes.inWholeNanoseconds
    }
}
