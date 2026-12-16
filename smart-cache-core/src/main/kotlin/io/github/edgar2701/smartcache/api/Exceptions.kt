// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

// Excepciones públicas (PLAN §5.2). Mensajes fijos: nunca contienen claves, valores ni mensajes de terceros (DM-28).
// Esqueleto de T-R.1.

/** Base de las excepciones de la librería. */
public open class SmartCacheException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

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
