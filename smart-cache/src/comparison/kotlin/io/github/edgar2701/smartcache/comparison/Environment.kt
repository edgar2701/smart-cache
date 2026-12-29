// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import com.sun.management.OperatingSystemMXBean
import io.github.edgar2701.smartcache.valkey.Docker
import java.io.File
import java.lang.management.ManagementFactory
import java.time.LocalDate
import java.util.Locale

/** The machine and the versions. No host name, user name or path. */
internal fun environment(command: String): String {
    val memory = (ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean).totalPhysicalMemorySize
    val docker = Docker.runOk("version", "--format", "{{.Server.Version}}")
    val (dockerCpus, dockerMemory) = Docker.runOk("info", "--format", "{{.NCPU}} {{.MemTotal}}").split(" ")
    return """
        - Date: ${LocalDate.now()}
        - CPU: ${cpu()}, ${Runtime.getRuntime().availableProcessors()} cores; memory: ${gibibytes(memory)}
        - OS: ${System.getProperty("os.name")} ${System.getProperty("os.version")}
        - JVM: ${System.getProperty("java.vm.name")} ${System.getProperty("java.runtime.version")}, maximum heap ${gibibytes(Runtime.getRuntime().maxMemory())}
        - Docker $docker, with $dockerCpus CPUs and ${gibibytes(dockerMemory.toLong())}
        - Valkey ${Docker.IMAGE.substringAfter(':').substringBefore('@')}; valkey-glide ${System.getProperty("comparison.glide")}; smart-cache ${System.getProperty("comparison.version")}
        - Command: `$command`
        """.trimIndent()
}

private fun gibibytes(bytes: Long): String = String.format(Locale.ROOT, "%.1f GiB", bytes / (1024.0 * 1024 * 1024))

private fun cpu(): String {
    val name =
        runCatching {
            val os = System.getProperty("os.name")
            when {
                os.startsWith("Mac") -> {
                    val process = ProcessBuilder("sysctl", "-n", "machdep.cpu.brand_string").start()
                    process.inputStream.bufferedReader().readText().trim().takeIf { process.waitFor() == 0 }
                }
                os.startsWith("Linux") ->
                    File("/proc/cpuinfo").useLines { lines ->
                        lines.firstOrNull { it.startsWith("model name") }?.substringAfter(':')?.trim()
                    }
                else -> null
            }
        }.getOrNull()
    return name?.takeIf { it.isNotEmpty() } ?: System.getProperty("os.arch")
}
