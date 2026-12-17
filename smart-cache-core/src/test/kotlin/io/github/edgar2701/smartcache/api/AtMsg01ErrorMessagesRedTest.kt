// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// AT-MSG01 (ACCEPTANCE-TESTS.md; PLAN T-2.1). Prueba en rojo: falla por el TODO("T-2.1") de checkExceptionMessage.
// Los constructores solo reciben el mensaje: el sentinela comprueba que no añaden clave, valor ni otros datos al texto; los mensajes
// dinámicos con claves o valores se prueban en sus tareas (fila de AT-MSG01).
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
            assertEquals(SENTINEL, construct(SENTINEL).message, "el constructor no añade datos al mensaje")
            rejectedInputs.forEach { input ->
                assertThrows(IllegalArgumentException::class.java) { construct(input) }
            }
        }

        // Los mensajes son fijos (DM-28): el mensaje de la causa (tercero) no se copia al de la excepción.
        val cause = RuntimeException(SENTINEL)
        listOf(SmartCacheException("fixed message", cause), L2UnavailableException("fixed message", cause)).forEach { error ->
            assertEquals("fixed message", error.message)
            assertFalse(error.message.orEmpty().contains(SENTINEL))
        }
    }

    private companion object {
        const val SENTINEL = "sentinel-key-value"
    }
}
