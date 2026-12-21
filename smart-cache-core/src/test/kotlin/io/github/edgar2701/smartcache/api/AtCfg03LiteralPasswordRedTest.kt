// SPDX-License-Identifier: Apache-2.0
@file:OptIn(InternalSmartCacheApi::class)

package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.api.SettingsRedFixtures.MINIMAL_VALID_LINES
import io.github.edgar2701.smartcache.api.SettingsRedFixtures.environment
import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

// AT-CFG03 (ACCEPTANCE-TESTS.md, dueña T-5.1; PLAN §5.6 DM-44: «valkey.password.env (…) Un valor literal (valkey.password) se rechaza»,
// PLAN-DEFECT-028). Prueba en rojo, de nivel U (source set test).
// Primera llamada que falla: `SmartCacheSettings.load(path, environment, logger)` (stub de T-5.1), dentro de `assertThrows`, como en
// AT-CFG01. El control (`valkey.password.env` con variable existente carga) va en el mismo método.
// El valor literal de la prueba es un centinela; el mensaje no puede repetirlo.
// El archivo literal tiene las mismas líneas válidas que MINIMAL_VALID_LINES salvo `valkey.password.env`, que se cambia por
// `valkey.password` con el literal: así el literal es el único motivo de rechazo.
// PLAN §5.6 no fija el formato del mensaje de rechazo (solo dice que se nombra `valkey.password` sin mostrar el valor). Por eso la
// prueba afirma que el mensaje contiene `valkey.password` y no contiene `valkey.password.env`; si el plan fija la forma exacta
// (p. ej. `valkey.password=`), la aserción debe cambiar a esa forma.
@Suppress("ktlint:standard:function-naming")
class AtCfg03LiteralPasswordRedTest {
    @Tag("AT-CFG03")
    @Tag("RED")
    @Test
    fun AT_CFG03_literalPassword_isRejected(
        @TempDir dir: Path,
    ) {
        val literalFile =
            SettingsRedFixtures.writeFile(
                dir,
                "contrasena-literal.properties",
                MINIMAL_VALID_LINES.filterNot { it.startsWith("valkey.password.env=") } + "valkey.password=$LITERAL_SENTINEL",
            )

        val error = assertThrows<IllegalArgumentException> { SmartCacheSettings.load(literalFile, environment) }
        assertTrue(error.message.orEmpty().contains("valkey.password"), "el mensaje nombra valkey.password")
        assertFalse(error.message.orEmpty().contains("valkey.password.env"), "el mensaje no nombra valkey.password.env")
        assertFalse(error.message.orEmpty().contains(LITERAL_SENTINEL), "el mensaje no muestra el valor literal")

        // Control: con valkey.password.env y una variable existente la configuración carga.
        val envFile = SettingsRedFixtures.writeFile(dir, "contrasena-por-entorno.properties", MINIMAL_VALID_LINES)
        assertNotNull(SmartCacheSettings.load(envFile, environment), "valkey.password.env con variable existente carga")
    }

    private companion object {
        /** Valor literal de contraseña de la prueba (centinela; no es un secreto real). */
        const val LITERAL_SENTINEL: String = "secreto-centinela"
    }
}
