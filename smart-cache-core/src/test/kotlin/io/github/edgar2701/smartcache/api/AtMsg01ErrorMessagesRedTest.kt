// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// AT-MSG01 (ACCEPTANCE-TESTS.md; PLAN T-2.1). Prueba en rojo: falla por el TODO("T-2.1") de checkExceptionMessage.
// El nombre del método lleva el ID para RedScan; ktlint no admite ese estilo de nombre, de ahí el @Suppress.
@Suppress("ktlint:standard:function-naming")
class AtMsg01ErrorMessagesRedTest {
    @Tag("AT-MSG01")
    @Tag("RED")
    @Test
    fun AT_MSG01_errorMessages_areEnglishOneLineAsciiUnder120() {
        val accepted = "a".repeat(120)
        val rejected = "a".repeat(121)
        val constructors: List<(String) -> SmartCacheException> =
            listOf(
                { SmartCacheException(it) },
                { L2UnavailableException(it) },
                { CodecException(it, CodecErrorReason.MAGIC) },
                { LoaderTimeoutException(it) },
                { ValueTooLargeException(it) },
                { CacheClosedException(it) },
            )
        // Entradas rechazadas: más de 120 caracteres, varias líneas y no ASCII.
        val rejectedInputs = listOf(rejected, "a\nb", "ñ")
        constructors.forEach { construct ->
            val message = construct(accepted).message.orEmpty()
            assertEquals(accepted, message)
            assertTrue(message.all { it.code in 0x20..0x7E }, "solo ASCII imprimible: $message")
            rejectedInputs.forEach { input ->
                assertThrows(IllegalArgumentException::class.java) { construct(input) }
            }
        }
    }
}
