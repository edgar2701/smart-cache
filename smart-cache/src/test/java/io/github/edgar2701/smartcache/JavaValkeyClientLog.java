// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

/**
 * The calls of the log of the Valkey client as Java writes them. They change the whole JVM, so only the child process of
 * {@code ValkeyClientLogTest} runs them.
 */
public final class JavaValkeyClientLog {
    private JavaValkeyClientLog() {}

    // The levels go as names: Kotlin cannot resolve System.Logger.Level in a signature of a Java source.
    public static void level(String level) {
        SmartCaches.setValkeyClientLog(System.Logger.Level.valueOf(level));
    }

    public static void file(String level, String fileName) {
        SmartCaches.setValkeyClientLog(System.Logger.Level.valueOf(level), fileName);
    }
}
