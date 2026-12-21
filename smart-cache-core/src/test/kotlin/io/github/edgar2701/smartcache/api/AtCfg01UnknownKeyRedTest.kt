// SPDX-License-Identifier: Apache-2.0
@file:OptIn(InternalSmartCacheApi::class)

package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.api.SettingsRedFixtures.ENDPOINTS_LINE
import io.github.edgar2701.smartcache.api.SettingsRedFixtures.MINIMAL_VALID_LINES
import io.github.edgar2701.smartcache.api.SettingsRedFixtures.environment
import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

// AT-CFG01 (ACCEPTANCE-TESTS.md, dueña T-5.1; PLAN §5.5, §5.6 DM-44, PLAN-DEFECT-028). Prueba en rojo, de nivel U (source set test).
// Primera llamada que falla: `SmartCacheSettings.load(path, environment, logger)` (stub de T-5.1), la sobrecarga de pruebas de
// PLAN-DEFECT-028. El stub se invoca dentro de `assertThrows`: Jupiter envuelve la excepción inesperada en un `AssertionFailedError`
// cuya causa es el `NotImplementedError`, y `verifyRedIsRed` recorre la cadena de causas.
// El control (misma clave escrita bien carga) va en el mismo método, como en AT-K03.
@Suppress("ktlint:standard:function-naming")
class AtCfg01UnknownKeyRedTest {
    @Tag("AT-CFG01")
    @Tag("RED")
    @Test
    fun AT_CFG01_unknownKey_failsAtStart(
        @TempDir dir: Path,
    ) {
        val typoFile =
            SettingsRedFixtures.writeFile(
                dir,
                "clave-desconocida.properties",
                listOf("valkey.endpont=localhost:6379") + MINIMAL_VALID_LINES.drop(1),
            )

        val error = assertThrows<IllegalArgumentException> { SmartCacheSettings.load(typoFile, environment) }
        assertTrue(
            error.message.orEmpty().contains("valkey.endpont"),
            "el mensaje nombra la clave desconocida",
        )

        // Control: la misma clave escrita bien carga, así que el rechazo anterior se debe solo al nombre de la clave.
        val validFile =
            SettingsRedFixtures.writeFile(dir, "clave-correcta.properties", listOf(ENDPOINTS_LINE) + MINIMAL_VALID_LINES.drop(1))
        assertNotNull(SmartCacheSettings.load(validFile, environment), "la clave escrita bien carga")
    }
}
