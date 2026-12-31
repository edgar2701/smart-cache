// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import io.github.edgar2701.smartcache.valkey.Docker
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.system.exitProcess

/** Entry point of `compareWithValkey`. */
internal fun main() {
    try {
        runBlocking { compare() }
    } catch (failure: Throwable) {
        failure.printStackTrace()
        exitProcess(1)
    }
    // The threads of GLIDE must not keep the process alive.
    exitProcess(0)
}

private suspend fun compare() {
    val wanted = System.getProperty("comparison.scenario")
    val scenarios = Scenario.entries.filter { wanted == null || it.id == wanted }
    require(scenarios.isNotEmpty()) {
        "unknown scenario '$wanted'; the valid ones are: ${Scenario.entries.joinToString { it.id }}"
    }
    val publish = System.getProperty("comparison.publish").toBoolean()
    require(!publish || wanted == null) { "only a complete run can be published: leave out -Pcomparison.scenario" }
    val document = File(System.getProperty("comparison.document"))
    // Fails now, not after the whole run, if the document cannot take the results.
    if (publish) withResults(document.readText(), "")
    val output = File(System.getProperty("comparison.output")).apply { mkdirs() }
    val results = File(output, "results.md")
    val runs = File(output, "runs.md")
    // Those of an earlier run must not be taken for the ones of this run, also if it fails.
    for (old in listOf(results, runs)) check(!old.exists() || old.delete()) { "cannot delete ${old.name}" }

    Docker.requireAvailable()

    Logs.redirectTo(File(output, "log.txt"))
    val started = System.nanoTime()

    fun progress(line: String) = println("[${(System.nanoTime() - started) / 1_000_000_000} s] $line")

    progress("warm-up of the JVM")
    warmUp()
    if (Scenario.TWO_INSTANCES in scenarios) checkNoOldReadsWithoutChanges()

    runs.writeText("| scenario | case | subject | run | figure | value |\n| --- | --- | --- | --- | --- | --- |\n")
    val samples = mutableListOf<Sample>()
    for (scenario in scenarios) {
        for (run in 0 until Parameters.RUNS) {
            // Each subject goes first, second and third once.
            for (kind in Kind.entries.indices.map { Kind.entries[(it + run) % Kind.entries.size] }) {
                progress("${scenario.id}, run ${run + 1} of ${Parameters.RUNS}, ${kind.label}")
                val ofRun =
                    withServer {
                        if (scenario.alwaysHealthy) {
                            healthy("${scenario.id}, ${kind.label}") { scenario.measure(it, kind) }
                        } else {
                            scenario.measure(it, kind)
                        }
                    }
                for (measured in ofRun) {
                    val sample = Sample(scenario, kind, run + 1, measured)
                    samples += sample
                    runs.appendText(runLines(sample))
                }
            }
        }
    }

    val command =
        "./gradlew :smart-cache:compareWithValkey" +
            (wanted?.let { " -Pcomparison.scenario=$it" } ?: "") + (if (publish) " -Pcomparison.publish" else "")
    val report =
        "${tables(samples)}\n\nEach cell: median (lowest–highest) of ${Parameters.RUNS} runs.\n\n" +
            "### Parameters\n\n${Parameters.describe()}\n\n### Environment\n\n${environment(command)}"
    results.writeText("$report\n")
    println("\n$report\n")
    if (publish) document.writeText(withResults(document.readText(), report))
    progress("done; results, runs and log in the build/comparison directory")
}

/** Every subject does some of everything before the first figure, so that none pays for a cold JVM. */
private suspend fun warmUp() {
    for (kind in Kind.entries) {
        withServer {
            healthy("warm-up, ${kind.label}") {
                reads(it, kind)
                changes(it, kind)
                missing(it, kind)
            }
        }
    }
}
