// SPDX-License-Identifier: Apache-2.0
@file:OptIn(InternalSmartCacheApi::class)

package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheLogger
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

// Ayudas comunes de AT-CFG01 a AT-CFG03 (PLAN §5.6, DM-44; PLAN-DEFECT-028). Solo datos de prueba: un archivo `java.util.Properties`
// con las claves mínimas válidas (DM-44), un entorno inyectado con las dos variables de credenciales y un registro que guarda
// los mensajes INFO. Ningún dato de este archivo es un secreto real.
internal object SettingsRedFixtures {
    /** Variable de entorno (inyectada) que nombra `valkey.username.env`. */
    const val USERNAME_VARIABLE: String = "SMARTCACHE_TEST_USERNAME"

    /** Variable de entorno (inyectada) que nombra `valkey.password.env`. */
    const val PASSWORD_VARIABLE: String = "SMARTCACHE_TEST_PASSWORD"

    /** Línea válida de `valkey.endpoints` (host:puerto, PLAN §5.6). */
    const val ENDPOINTS_LINE: String = "valkey.endpoints=localhost:6379"

    /** Entorno inyectado: las dos variables de credenciales existen; cualquier otra no. */
    val environment: (String) -> String? = { name ->
        if (name == USERNAME_VARIABLE || name == PASSWORD_VARIABLE) "variable-presente" else null
    }

    /** Líneas de credenciales por nombre de variable (sin valores literales). */
    val CREDENTIAL_NAME_LINES: List<String> =
        listOf("valkey.username.env=$USERNAME_VARIABLE", "valkey.password.env=$PASSWORD_VARIABLE")

    /** Archivo mínimo válido de DM-44 (endpoints, modo y credenciales por nombre de variable). */
    val MINIMAL_VALID_LINES: List<String> = listOf(ENDPOINTS_LINE, "valkey.mode=standalone") + CREDENTIAL_NAME_LINES

    /** Escribe [lines] en `dir/name` y devuelve la ruta. */
    fun writeFile(
        dir: Path,
        name: String,
        lines: List<String>,
    ): Path {
        val file = dir.resolve(name)
        Files.write(file, lines)
        return file
    }
}

/** Registro de pruebas: guarda los mensajes INFO para comprobar el registro del modo `ttl-only` (PLAN §8.1). */
internal class CapturingLogger : SmartCacheLogger {
    val infoMessages: MutableList<String> = CopyOnWriteArrayList()

    override fun info(message: String) {
        infoMessages.add(message)
    }

    override fun warn(message: String) = Unit

    override fun debug(message: String) = Unit
}
