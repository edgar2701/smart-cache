// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * What the child JVM runs: a `local` [SmartCaches] used end to end, or (the control) a direct load of `BaseClient`.
 * Loading `BaseClient` loads GLIDE's native library, so `local` must never touch it (PLAN §5.1).
 */
internal object LocalLoadProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        when (args.single()) {
            "local" -> {
                val caches = SmartCaches.local()
                val cache = caches.cache<String, String>("probe", source = { "value" }) { ttl = kotlin.time.Duration.parse("1m") }
                kotlinx.coroutines.runBlocking {
                    check(cache.get("k") == "value")
                    cache.put("k", "other")
                    cache.invalidate("k")
                    cache.write("k") { "written" }
                }
                caches.close()
            }

            "control" -> {
                Class.forName("glide.api.BaseClient")
            }

            else -> {
                error("unknown mode")
            }
        }
    }
}

/** Brief, "Pruebas": creating a `local` cache does not load the class `BaseClient`. */
class LocalLoadsNoGlideTest {
    private fun classesLoadedBy(mode: String): List<String> {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process =
            ProcessBuilder(
                java,
                "-Xlog:class+load=info:stdout",
                "-cp",
                System.getProperty("java.class.path"),
                LocalLoadProbe::class.java.name,
                mode,
            ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the probe JVM did not finish")
        assertEquals(0, process.exitValue(), "the probe JVM failed:\n${output.takeLast(2000)}")
        return output.lines()
    }

    @Test
    fun `the control sees the class log when a direct load of BaseClient shows up`() {
        val loaded = classesLoadedBy("control")
        assertTrue(loaded.any { "glide.api.BaseClient " in it }, "the log format changed: no BaseClient in the control run")
    }

    @Test
    fun `local mode loads no GLIDE class`() {
        val loaded = classesLoadedBy("local")

        assertTrue(loaded.any { "io.github.edgar2701.smartcache.SmartCaches " in it }, "the probe did not run the library")
        assertFalse(loaded.any { "glide." in it }, "GLIDE classes loaded: ${loaded.filter { "glide." in it }.take(5)}")
        assertFalse(loaded.any { "GlideL2Store" in it }, "GlideL2Store loaded by local")
    }
}
