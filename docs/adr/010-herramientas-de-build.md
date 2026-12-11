# ADR-010: Herramientas de build (DM-3 y DM-42)
Estado: Aceptado
Fecha: 2026-12-11

## Contexto / pregunta
DM-3 (PLAN §14, **DECIDIDA**) fija qué herramientas de build se adoptan. DM-42 (decidido el 2026-12-10) añade el plugin CycloneDX para el SBOM. Este ADR registra esas decisiones y comprueba que cada herramienta adoptada existe en su ecosistema oficial. No reabre ninguna decisión del mantenedor.

La pregunta es: ¿qué herramientas de build se adoptan y cuáles no, y existen las adoptadas como plugin de Gradle?

## Alternativas evaluadas (≥ 2) y criterios
Criterios: existencia de la herramienta o del plugin de Gradle en su fuente oficial, integración con el build de Gradle, y automatización frente a coste de mantenimiento.

| Herramienta | Decisión | Alternativa descartada y motivo registrado en PLAN |
|---|---|---|
| Spotless + ktlint | **Adoptada** (DM-3) | No se registra alternativa en PLAN. |
| Validación ABI integrada de Kotlin | **Adoptada** (DM-3) | No se registra alternativa en PLAN. |
| Plugin CycloneDX (SBOM) | **Adoptado** (DM-42) | SBOM manual con `gradle dependencies`: sin formato estándar. Sin procedencia: el binario publicado no se puede relacionar con el código. |
| Dokka | **No adoptada** (DM-3) | Adoptarla: más automatización. Se documenta con `javadoc`. |
| `com.vanniktech.maven.publish` | **No adoptado** (DM-3) | Adoptarlo: más automatización. La publicación usa `maven-publish` + `signing`; T-11.1 pasa a L. |
| JMH | **No adoptado** (DM-3) | Adoptarlo: más automatización. |

Alternativas de DM-3 y DM-42 que no se adoptan, en las filas de arriba: adoptar Dokka, el plugin de publicación o JMH (DM-3), y el SBOM manual o la falta de procedencia (DM-42).

## Método
Fuentes de la decisión: PLAN §14, DM-3 **DECIDIDA** y DM-42 **DECIDIDA** (2026-12-10).

Comprobaciones externas, consulta del 2026-12-11 (fecha local):
1. Spotless: README del proyecto en https://github.com/diffplug/spotless. Contiene el identificador de plugin de Gradle `com.diffplug.spotless` y el soporte de ktlint («ktlint 0.34+ support»). Además, la página del plugin en el portal de plugins de Gradle responde con HTTP 200 (URL no enlazada, ver Resultado).
2. ktlint como plugin de Gradle: el portal de plugins de Gradle tiene el plugin `org.jlleitschuh.gradle.ktlint` (HTTP 200, consulta del 2026-12-11). El proyecto usa Spotless con ktlint, como se indica en el punto 1.
3. Validación ABI integrada de Kotlin: documentación oficial en https://kotlinlang.org/docs/gradle-binary-compatibility-validation.html (HTTP 200). Dice: «The Kotlin Gradle plugin includes support for binary compatibility validation».
4. Plugin CycloneDX para Gradle: README del proyecto en https://github.com/CycloneDX/cyclonedx-gradle-plugin, que contiene `id 'org.cyclonedx.bom'`. La página del plugin en el portal de plugins de Gradle también responde (HTTP 200).

Entorno: macOS, `curl` del sistema.

## Resultado
- Spotless: plugin de Gradle existente (`com.diffplug.spotless`), con soporte de ktlint.
- ktlint: plugin de Gradle existente en el portal (`org.jlleitschuh.gradle.ktlint`). Se usa a través de Spotless.
- Validación ABI: integrada en el Kotlin Gradle plugin, según la documentación oficial de Kotlin.
- CycloneDX: plugin de Gradle existente (`org.cyclonedx.bom`).
- Versiones: no se fijan en este ADR. Discrepancia pendiente para T-0.5: la página del portal de plugins de Gradle muestra 3.6.1 para `org.cyclonedx.bom`, mientras que el artefacto Maven `org.cyclonedx:cyclonedx-gradle-plugin` tiene como última versión 1.4.0. T-0.5 debe comprobar cuál es la versión correcta antes de fijarla en `libs.versions.toml`.
- Nota: el dominio del portal de plugins de Gradle (`plugins.gradle.org`) está en la lista de AT-OS10 para `.md` desde el 2026-12-11 (decisión del mantenedor, nota de AT-OS10). Las comprobaciones de los puntos 2 y 4 se citan por nombre de plugin.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
1. Se adoptan Spotless con ktlint, la validación ABI integrada de Kotlin y el plugin CycloneDX (DM-3 y DM-42).
2. No se adoptan Dokka (la documentación de la API se genera con `javadoc`), el plugin `com.vanniktech.maven.publish` (la publicación usa `maven-publish` + `signing`) ni JMH (DM-3).
3. Consecuencias en PLAN §11: T-11.1 pasa a L por el uso de `maven-publish` + `signing`; el SBOM CycloneDX y la atestación de procedencia van en `release.yml` (T-11.2, ADR-028).
4. Las versiones de los plugins las fija T-0.5 en `gradle/libs.versions.toml`, con la discrepancia de CycloneDX indicada arriba.

## Pendiente (enmienda 2026-12-11)
- La tabla de alternativas no registra ninguna alternativa para Spotless + ktlint ni para la validación ABI, y la plantilla exige ≥ 2. Deuda registrada en PLAN §11, T-0.6, punto 7. Hasta completarla, la sección de alternativas de este ADR está incompleta.
- La discrepancia de CycloneDX (3.6.1 frente a 1.4.0) quedó resuelta en T-0.5: se usa el plugin `org.cyclonedx.bom` en 3.6.1 (`gradle/libs.versions.toml`, ADR-027).
