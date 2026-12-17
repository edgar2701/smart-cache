// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

// Excepciones públicas (PLAN §5.2). Mensajes fijos: nunca contienen claves, valores ni mensajes de terceros (DM-28).
// Esqueleto de T-R.1.

/** Base de las excepciones de la librería. Valida el mensaje al construirse (AT-MSG01, T-2.1). */
public open class SmartCacheException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
    init {
        // Llamada en init a propósito: AT-MSG01 debe fallar por TODO("T-2.1") y no por una aserción (PLAN §9.3, PLAN-DEFECT-007).
        // T-2.1: si el mensaje no cumple la regla, `IllegalArgumentException` sustituye al error original en la ruta de errores;
        // al implementar, los mensajes internos deben ser constantes que la cumplan (la validación es de contrato, no de datos).
        checkExceptionMessage(message)
    }
}

/** Regla de mensajes de excepción: inglés, una línea, ASCII, ≤ 120 caracteres (AT-MSG01). Stub de T-2.1. */
internal fun checkExceptionMessage(message: String): Unit = TODO("T-2.1")

public class L2UnavailableException(
    message: String,
    cause: Throwable? = null,
) : SmartCacheException(message, cause)

public class CodecException(
    message: String,
    public val reason: CodecErrorReason,
) : SmartCacheException(message)

public class LoaderTimeoutException(
    message: String,
) : SmartCacheException(message)

public class ValueTooLargeException(
    message: String,
) : SmartCacheException(message)

public class CacheClosedException(
    message: String,
) : SmartCacheException(message)
