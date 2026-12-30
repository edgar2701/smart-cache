// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.SmartCaches

/** Call it before you create the first SmartCaches. */
fun configureValkeyClientLog() {
    SmartCaches.setValkeyClientLog(System.Logger.Level.WARNING)
}

/** Call it before you create the first SmartCaches: the Valkey client logs to files, not to standard output. */
fun configureValkeyClientLogForJsonOutput() {
    SmartCaches.setValkeyClientLog(System.Logger.Level.WARNING, "valkey-client.log")
}
