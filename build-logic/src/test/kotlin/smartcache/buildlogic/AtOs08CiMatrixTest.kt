// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File

// AT-OS08 ciMatrixCoversSupportedJdks. ci.yml runs the build on JDK 11, 17 and 21; the aggregator job `ci` has `needs`
// on all the required jobs, and it runs on pull requests and on push to `develop`.

/**
 * Triggers of the workflow: `pull_request` key and `push` only to the `develop` branch. It tolerates the YAML format
 * (inline or block list, with or without quotes), but not what changes the meaning: the list of `push` branches must be
 * exactly `develop`.
 */
private object CI_TRIGGERS {
    private val PULL_REQUEST_KEY = Regex("""^\s*pull_request:""")
    private val PUSH_KEY = Regex("""^(\s*)push:""")
    private val BRANCHES_KEY = Regex("""^\s*branches:(.*)$""")

    fun containsMatchIn(text: String): Boolean {
        val lines = ("\n" + text).substringAfter("\non:", missingDelimiterValue = "").lines()
        val block = lines.drop(1).takeWhile { it.isEmpty() || it[0].isWhitespace() }
        return block.any { PULL_REQUEST_KEY.containsMatchIn(it) } && pushBranches(block) == listOf("develop")
    }

    /** Branches of `push`, or null if there is no `push` or it has no `branches`. */
    private fun pushBranches(block: List<String>): List<String>? {
        val start = block.indexOfFirst { PUSH_KEY.containsMatchIn(it) }
        if (start < 0) return null
        val indent = PUSH_KEY.find(block[start])!!.groupValues[1].length
        val body = block.drop(start + 1).takeWhile { it.isBlank() || it.length - it.trimStart().length > indent }
        val at = body.indexOfFirst { BRANCHES_KEY.containsMatchIn(it) }
        if (at < 0) return null
        val inline = BRANCHES_KEY.find(body[at])!!.groupValues[1]
        val items =
            if (inline.isNotBlank()) {
                listOf(inline)
            } else {
                body.drop(at + 1).takeWhile { it.isBlank() || it.trimStart().startsWith("-") }
            }
        return items.flatMap { it.trim().removePrefix("-").split(",") }
            .map { it.trim().trim('[', ']', ' ').trim('\'', '"') }
            .filter { it.isNotEmpty() }
    }
}
private val REQUIRED_CI_NEEDS = listOf("build", "valkey", "codeql", "dependency-review")

@Tag("AT-OS08")
class AtOs08CiMatrixTest {

    @Test
    fun ciMatrixCoversSupportedJdks() {
        val ci = File(repoRoot(), ".github/workflows/ci.yml").readText()
        // Guard: with no jobs read, the checks would pass empty.
        assertTrue(WorkflowRules.jobs(ci).isNotEmpty(), "ci.yml has no jobs")
        assertEquals(listOf(11, 17, 21), WorkflowRules.matrixJdks(ci, "build"))
        assertTrue(
            WorkflowRules.needsOf(ci, "ci").containsAll(REQUIRED_CI_NEEDS),
            "the ci job has no needs on $REQUIRED_CI_NEEDS: ${WorkflowRules.needsOf(ci, "ci")}",
        )
        assertTrue(CI_TRIGGERS.containsMatchIn(ci), "ci.yml does not run on pull_request and on push to develop")
    }

    // NEG: a matrix without JDK 21 and an aggregator that does not wait for the build job are reported.
    @Test
    fun ciMatrixCoversSupportedJdks_neg() {
        val sinJdk21 = """
            jobs:
              build:
                strategy:
                  matrix:
                    jdk: [11, 17]
              ci:
                needs: [verify]
        """.trimIndent()
        assertEquals(listOf(11, 17), WorkflowRules.matrixJdks(sinJdk21, "build"))
        assertTrue(!WorkflowRules.needsOf(sinJdk21, "ci").containsAll(REQUIRED_CI_NEEDS))
    }

    // POS: equivalent YAML format (quotes, branch in a block list, different order).
    @Test
    fun ciMatrixCoversSupportedJdks_posAlternativeFormat() {
        val alternativo = "on:\n  push:\n    branches:\n      - 'develop'\n  pull_request:\npermissions:\n"
        assertTrue(CI_TRIGGERS.containsMatchIn(alternativo))
    }

    // NEG: a workflow that only runs on pull_request does not comply.
    @Test
    fun ciMatrixCoversSupportedJdks_negTriggers() {
        assertTrue(!CI_TRIGGERS.containsMatchIn("on:\n  pull_request:\npermissions:\n"))
        assertTrue(!CI_TRIGGERS.containsMatchIn("on:\n  pull_request:\n  push:\n    branches: [main]\n"))
    }

    // NEG: the push branch must be exactly `develop`, not a list that includes it nor a similar name.
    @Test
    fun ciMatrixCoversSupportedJdks_negListWithMain() {
        assertTrue(!CI_TRIGGERS.containsMatchIn(triggers("branches: [main, develop]")))
    }

    @Test
    fun ciMatrixCoversSupportedJdks_negSimilarName() {
        assertTrue(!CI_TRIGGERS.containsMatchIn(triggers("branches: [develop-old]")))
    }

    @Test
    fun ciMatrixCoversSupportedJdks_negPattern() {
        assertTrue(!CI_TRIGGERS.containsMatchIn(triggers("branches: ['develop/**']")))
    }

    @Test
    fun ciMatrixCoversSupportedJdks_negPullRequestTarget() {
        assertTrue(!CI_TRIGGERS.containsMatchIn("on:\n  pull_request_target:\n  push:\n    branches: [develop]\n"))
    }

    // POS: equivalent formats of the same rule.
    @Test
    fun ciMatrixCoversSupportedJdks_posFormats() {
        assertTrue(CI_TRIGGERS.containsMatchIn(triggers("branches: [develop]")))
        assertTrue(CI_TRIGGERS.containsMatchIn(triggers("branches: [ 'develop' ]")))
        assertTrue(CI_TRIGGERS.containsMatchIn(triggers("branches: \"develop\"")))
        assertTrue(CI_TRIGGERS.containsMatchIn(triggers("branches:\n      - develop")))
    }

    private fun triggers(branches: String) = "on:\n  pull_request:\n  push:\n    $branches\npermissions:\n"
}
