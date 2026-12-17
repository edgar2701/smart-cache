// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// Las filas de invariantes (INV-I*) de ACCEPTANCE-TESTS.md tienen dueño y sus pruebas RED deben contarse en verifyRedIsRed.
// Sin el prefijo INV, la fila no tiene dueño y el método RED queda «sin ID».
@Tag("UT-RED-TAG")
class RedScanInvTest {
    @Test
    fun acceptanceOwners_readsInvariantRows() {
        val row = "| INV-I5 | `INV_I5_singleSenderKeepsSequenceMonotonic` | core · test | U | T-4.4 | — | — | 008 |"
        assertEquals(mapOf("INV-I5" to "T-4.4"), RedScan.acceptanceOwners(listOf(row)))
    }

    @Test
    fun idForMethod_matchesInvariantMethodName() {
        val ids = listOf("INV-I5", "INV-I1")
        assertEquals("INV-I5", RedScan.idForMethod("INV_I5_singleSenderKeepsSequenceMonotonic", ids))
    }
}
