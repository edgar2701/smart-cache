// SPDX-License-Identifier: Apache-2.0
@file:OptIn(InternalSmartCacheApi::class)

package io.github.edgar2701.smartcache.api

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

// AT-CFG02 (ACCEPTANCE-TESTS.md, dueña T-5.1; PLAN §5.6 DM-44: «invalidation.ttlOnly.acknowledgeStaleL1 obligatoria con ttl-only;
// sin ella ⇒ error al arrancar; el modo se registra en INFO», PLAN-DEFECT-028). Prueba en rojo, de nivel U (source set test).
// Primera llamada que falla: `SmartCacheSettings.load(path, environment, logger)` (stub de T-5.1), fuera de cualquier aserción
// de contenido; se invoca dentro de `assertThrows`, como en AT-CFG01. El control (con la confirmación) va en el mismo método.
// El texto exacto del mensaje INFO no está fijado: la prueba exige solo que el registro contenga el modo `ttl-only`.
@Suppress("ktlint:standard:function-naming")
class AtCfg02TtlOnlyAcknowledgementRedTest {
    @Tag("AT-CFG02")
    @Tag("RED")
    @Test
    fun AT_CFG02_ttlOnlyWithoutAcknowledgement_fails(
        @TempDir dir: Path,
    ) {
        val ttlOnlyLines = MINIMAL_VALID_LINES + "invalidation.mode=ttl-only"
        val withoutAcknowledgement =
            SettingsRedFixtures.writeFile(dir, "ttl-only-sin-confirmacion.properties", ttlOnlyLines)

        val error =
            assertThrows<IllegalArgumentException> {
                SmartCacheSettings.load(withoutAcknowledgement, environment)
            }
        assertTrue(
            error.message.orEmpty().contains("invalidation.ttlOnly.acknowledgeStaleL1"),
            "el mensaje nombra la clave de confirmación",
        )

        // Control: con la confirmación la configuración carga y el modo queda registrado en INFO.
        val withAcknowledgement =
            SettingsRedFixtures.writeFile(
                dir,
                "ttl-only-con-confirmacion.properties",
                ttlOnlyLines + "invalidation.ttlOnly.acknowledgeStaleL1=true",
            )
        val logger = CapturingLogger()
        assertNotNull(SmartCacheSettings.load(withAcknowledgement, environment, logger), "con la confirmación la carga termina")
        assertTrue(
            logger.infoMessages.any { it.contains("ttl-only") },
            "el modo ttl-only se registra en INFO",
        )
    }
}
