# Plan-defect: verificación PGP/firma de valkey-glide retrasada a T-6.4

## Cited section

PLAN.md fila T-6.4; ADR-029 (DM-20); R-65 en RISKS.md; ADR-027 §"Contraste de huellas críticas" (filas Valkey/glide y Caffeine).

## Defect

El plan fija `io.valkey:valkey-glide:2.6.0` como única librería L2 (PLAN §5.6, V-1) y la apunta a T-6.4, pero no hay fuente oficial publicada para la clave PGP que firma el artefacto de Glide. ADR-027 ya aceptó el riesgo para kotlinx y lz4-java con revisión obligatoria antes de publicar, y R-65 marca Valkey/glide como crítica sin fuente oficial, riesgo aceptado hasta T-11.1. Aceptar Glide ahora con una `<trusted-key>` inventada o sin fuente oficial violaría el principio de no inventar identidades (PLAN §0.11: detente y abre un plan-defect en lugar de inventar nombres, constantes ni comportamientos).

## Evidence

- RISKS.md R-65: "Valkey/glide y Caffeine no están en el catálogo. … Riesgo aceptado por el mantenedor (2026-12-15) hasta T-11.1; revisión obligatoria antes de la primera publicación."
- ADR-027, tabla "Contraste de huellas críticas": "Valkey/glide, Caffeine | No están en el catálogo ni en la metadata (comprobado 2026-12-14) | — | No aplica: no hay clave que contrastar".
- `gradle/verification-metadata.xml` y `docs/unsigned-dependencies.md`: no contienen `io.valkey:valkey-glide`.
- `smart-cache-valkey/build.gradle.kts`: no declara `valkey-glide` (solo `api(project(":smart-cache-core"))`); el módulo es esqueleto (T-0.6), reemplazado por fuentes reales en T-1.x.

## Task blocked

T-6.4 (ValkeyConnection.builder(), configuración segura por defecto, DM-20; ADR-029). El esqueleto de valkey no se puede cerrar sin el artefacto verificado.

## Proposed resolution (optional)

1. No añadir `io.valkey:valkey-glide` a `gradle/verification-metadata.xml` ni a `docs/unsigned-dependencies.md` hasta T-6.4.
2. No añadir `<trusted-key>` con identidad no contrastada para Glide.
3. Quitar de `PomRules.EXPECTED_SCOPES_BY_MODULE` y `ModularityRules.M4_ALLOWED_EXTERNAL_TYPES_BY_MODULE` las entradas que asumen que valkey-glide ya está presente (módulo esqueleto).
4. Revisar en T-6.4: fuente oficial de la clave PGP de Glide, contraste, y entonces añadir la verificación (firma o SHA-256 en `unsigned-dependencies.md`).

## Estado

Pendiente de decisión del mantenedor. La premisa de este documento (verificación de Glide en T-6.4) contradice R-65 en
RISKS.md (riesgo aceptado hasta T-11.1). Mientras no se decida, las reglas de AT-M03 y AT-M12 para valkey se mantienen
(M-3 y M-4 las exigen), y no se cambia ninguna prueba para que pase.
