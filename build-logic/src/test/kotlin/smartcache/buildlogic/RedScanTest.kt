// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// UT-RED-TAG, lectura de las pruebas RED para verifyRedIsRed (PLAN §9.3; PLAN T-0.7). Nivel B: reglas de build.
// Cubre cómo se encuentran las pruebas con @Tag("RED"), cómo se asocian a su ID de ACCEPTANCE-TESTS, cómo se
// lee la cadena de causas de un informe JUnit y cuándo un fallo es un timeout.

@Tag("UT-RED-TAG")
class RedScanTest {

    @Test
    fun redMethodNames_findsOnlyTaggedMethods() {
        val source = """
            class Sample {
                @Test
                @Tag("RED")
                fun AT_K03_loaderNull_isNotCached() {}

                @Test
                fun AT_K04_plainTest() {}

                @Test
                @Tag("RED")
                fun AT_K05_other() {}
            }
        """.trimIndent()
        assertEquals(listOf("AT_K03_loaderNull_isNotCached", "AT_K05_other"), RedScan.redMethodNames(source))
    }

    @Test
    fun idForMethod_picksTheLongestIdWithUnderscoreBoundary() {
        val ids = listOf("AT-K03", "AT-K03b", "AT-K0")
        assertEquals("AT-K03", RedScan.idForMethod("AT_K03_loaderNull_isNotCached", ids))
        assertEquals("AT-K03b", RedScan.idForMethod("AT_K03b_suffix", ids))
    }

    @Test
    fun idForMethod_requiresAnUnderscoreBoundary_neg() {
        assertNull(RedScan.idForMethod("AT_K035_loader", listOf("AT-K03")))
        assertNull(RedScan.idForMethod("AT_K99_x", listOf("AT-K03")))
    }

    @Test
    fun acceptanceOwners_readsOwnerOfEachTestRow() {
        val lines = listOf(
            "| ID | Nombre | Módulo · source set | Nivel | Dueña | Precondición | Acción | Resultado esperado | REQ |",
            "|---|---|---|---|---|---|---|---|---|",
            "| AT-K03 | `loaderNull` | core · test | U | T-5.3 | — | — | — | 005 |",
            "| AT-M16 | `coreBuilds` | build-logic | B | T-0.8a | desc | 010 |",
            "| CT-L2-01 | `setThenGet` | caso de CT-L2-IM |",
            "| CT-L2-IM (casos CT-L2-01…07) | testkit · test | C | T-3.2 | 009 |",
        )
        assertEquals(
            mapOf("AT-K03" to "T-5.3", "AT-M16" to "T-0.8a", "CT-L2-IM" to "T-3.2"),
            RedScan.acceptanceOwners(lines),
        )
    }

    @Test
    fun causesOf_readsTheNotImplementedChain() {
        val report = """
            java.lang.IllegalStateException: wrapper
                at Sample.test(Sample.kt:3)
            Caused by: java.lang.NotImplementedError: An operation is not implemented: T-0.6
                at Sample.stub(Sample.kt:9)
        """.trimIndent()
        val causes = RedScan.causesOf(report)
        assertTrue(causes.contains(RedCause("java.lang.NotImplementedError", "An operation is not implemented: T-0.6")))
        assertTrue(causes.any { it.className == "java.lang.IllegalStateException" })
    }

    @Test
    fun isTimeout_detectsRunTestTimeouts() {
        val timeout = listOf(RedCause("kotlinx.coroutines.TimeoutCancellationException", "timed out"))
        assertTrue(RedScan.isTimeout(timeout))
        assertFalse(RedScan.isTimeout(listOf(RedCause("java.lang.NotImplementedError", "T-0.6"))))
    }
}
