// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import java.util.Locale

/** The figures of one subject in one run of one case. */
internal data class Sample(
    val scenario: Scenario,
    val kind: Kind,
    val run: Int,
    val measured: Measured,
)

/** One table per scenario; each cell is `median (lowest–highest)` of the runs. */
internal fun tables(samples: List<Sample>): String =
    samples.groupBy { it.scenario }.entries.joinToString("\n\n") { (scenario, ofScenario) ->
        "### ${scenario.title} (`${scenario.id}`)\n\n" + table(ofScenario)
    }

private fun table(samples: List<Sample>): String {
    val cases = samples.map { it.measured.case }.distinct()
    val withCase = cases.any { it.isNotEmpty() }
    val names =
        samples
            .first()
            .measured.figures
            .map { it.name }
    val header = listOfNotNull("case".takeIf { withCase }, "subject") + names
    val rows =
        cases.flatMap { case ->
            Kind.entries.map { kind ->
                val runs = samples.filter { it.measured.case == case && it.kind == kind }
                val cells =
                    names.indices.map { index ->
                        val format =
                            runs
                                .first()
                                .measured.figures[index]
                                .format
                        cell(summarize(runs.map { it.measured.figures[index].value }), format)
                    }
                listOfNotNull(case.takeIf { withCase }, kind.label) + cells
            }
        }
    return (listOf(header, header.map { "---" }) + rows).joinToString("\n") { it.joinToString(" | ", "| ", " |") }
}

private fun cell(
    summary: Summary,
    format: Format,
): String = "${written(summary.median, format)} (${written(summary.lowest, format)}–${written(summary.highest, format)})"

/** Every raw figure of one run, one line each. */
internal fun runLines(sample: Sample): String =
    sample.measured.figures.joinToString("") {
        "| ${sample.scenario.id} | ${sample.measured.case} | ${sample.kind.label} | ${sample.run} | ${it.name} " +
            "| ${written(it.value, it.format)} |\n"
    }

private fun written(
    value: Double,
    format: Format,
): String =
    when (format) {
        Format.COUNT -> {
            if (value % 1.0 == 0.0) text("%,.0f", value) else text("%,.1f", value)
        }

        Format.RATE -> {
            text("%,.0f", value)
        }

        Format.RATIO -> {
            text("%,.2f", value)
        }

        Format.PERCENT -> {
            text("%.2f %%", value)
        }

        Format.TIME -> {
            duration(value)
        }

        Format.SINCE -> {
            when (value) {
                NEVER -> "none"
                ONGOING -> "still at the end"
                else -> duration(value)
            }
        }
    }

private fun duration(nanos: Double): String =
    when {
        nanos == 0.0 -> "0 s"
        nanos < 10_000 -> text("%.2f µs", nanos / 1e3)
        nanos < 1_000_000 -> text("%.0f µs", nanos / 1e3)
        nanos < 1_000_000_000 -> text("%.1f ms", nanos / 1e6)
        else -> text("%.2f s", nanos / 1e9)
    }

private fun text(
    pattern: String,
    value: Double,
): String = String.format(Locale.ROOT, pattern, value)
