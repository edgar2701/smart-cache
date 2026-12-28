// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import glide.api.logging.Logger

/** Call it before you create the first SmartCaches. */
fun configureGlideLogging() {
    Logger.setLoggerConfig(Logger.Level.WARN)
}

/** Call it before you create the first SmartCaches: GLIDE's log goes to files, not to standard output. */
fun configureGlideLoggingForJsonOutput() {
    Logger.setLoggerConfig(Logger.Level.WARN, "glide.log")
}
