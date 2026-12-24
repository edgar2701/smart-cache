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

5. (2026-12-14, T-0.6 paso 7) Alternativas de formato: plugin `org.jlleitschuh.gradle.ktlint` (portal, HTTP 200, última versión 15.0.1; README: ktlint mínimo 1.0.1); `com.ncorti.ktfmt.gradle` (portal, última versión 0.29.0); README de Spotless (`plugin-gradle/README.md`): lista ktfmt y ktlint como pasos de Kotlin.
6. (2026-12-14) Alternativas de ABI: documentación oficial de la validación integrada (`abiValidation {}` con `@OptIn(ExperimentalAbiValidation::class)`, sin versión de inicio citada); README de `Kotlin/binary-compatibility-validator` (plugin `org.jetbrains.kotlinx.binary-compatibility-validator` 0.18.2, Maven Central, en modo de mantenimiento); plugin `me.champeau.gradle.japicmp` (portal, versión 0.4.6; descripción del portal: plugin de Gradle para JApicmp, comparación de bytecode). El README de japicmp no se pudo leer.

Entorno: macOS, `curl` del sistema.

## Resultado
- Spotless: plugin de Gradle existente (`com.diffplug.spotless`), con soporte de ktlint.
- ktlint: plugin de Gradle existente en el portal (`org.jlleitschuh.gradle.ktlint`). Se usa a través de Spotless.
- Validación ABI: integrada en el Kotlin Gradle plugin, según la documentación oficial de Kotlin.
- CycloneDX: plugin de Gradle existente (`org.cyclonedx.bom`).
- Versiones: no se fijan en este ADR. La discrepancia de CycloneDX que señalaba este punto se resolvió en T-0.5 (ver «Pendiente»).
- Nota: el dominio del portal de plugins de Gradle (`plugins.gradle.org`) está en la lista de AT-OS10 para `.md` desde el 2026-12-11 (decisión del mantenedor, nota de AT-OS10). Las comprobaciones de los puntos 2 y 4 se citan por nombre de plugin.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
1. Se adoptan Spotless con ktlint, la validación ABI integrada de Kotlin y el plugin CycloneDX (DM-3 y DM-42).
2. No se adoptan Dokka (la documentación de la API se genera con `javadoc`), el plugin `com.vanniktech.maven.publish` (la publicación usa `maven-publish` + `signing`) ni JMH (DM-3).
3. Consecuencias en PLAN §11: T-11.1 pasa a L por el uso de `maven-publish` + `signing`; el SBOM CycloneDX y la atestación de procedencia van en `release.yml` (T-11.2, ADR-028). Para 0.1.0 no se aplica: se publica desde la máquina del mantenedor, sin `release.yml`, atestación ni SBOM (PLAN.md §7, tarea 9), y la documentación de la API va en el JAR de fuentes, sin `javadoc` generado.
4. Las versiones de los plugins las fija T-0.5 en `gradle/libs.versions.toml`, con la discrepancia de CycloneDX indicada arriba.

## Alternativas evaluadas para Spotless+ktlint y para la validación ABI (2026-12-14)

Cierra la deuda de T-0.6 punto 7 (issue #13). Criterios: existencia verificada en la fuente oficial, integración con el build de Gradle, estado de mantenimiento y coste para el proyecto.

**Formato (Spotless + ktlint):**

| Opción | Verificación | Resultado |
|---|---|---|
| A. Spotless + ktlint (**adoptada**, DM-3) | Plugin `com.diffplug.spotless` 8.12.0 en portal y Maven Central; README con soporte de ktlint | Se mantiene. Un solo plugin de formato, ktlint 1.8.0 fijado en el catálogo |
| B. Plugin ktlint directo, `org.jlleitschuh.gradle.ktlint` | Portal (200), última versión 15.0.1; README: ktlint mínimo 1.0.1 | Descartada: mismo formateador sin Spotless, y DM-3 ya fija Spotless. Compatibilidad con ktlint 1.8.0 no probada |
| C. Spotless con ktfmt en lugar de ktlint | README de Spotless: ktfmt es un paso de Kotlin | Descartada: cambia el estilo de código (ktfmt, no ktlint) y DM-3 fija ktlint. Cambiarlo requiere decisión del mantenedor |

**Validación ABI:**

| Opción | Verificación | Resultado |
|---|---|---|
| A. Validación integrada de Kotlin Gradle plugin (**adoptada**, DM-3) | Documentación oficial: `abiValidation {}` | Se mantiene, con un riesgo: la función está marcada como experimental (`@OptIn(ExperimentalAbiValidation)`). Mitigación: versión de Kotlin fija en 2.3.21, dump de API en el repositorio (T-R.1) y revisión al cambiar de Kotlin |
| B. kotlinx binary-compatibility-validator 0.18.2 | Maven Central y portal; README: el plugin está en modo de mantenimiento y las funciones nuevas van a la validación integrada | Descartada como primera opción: no recibe funciones nuevas. Es la alternativa de respaldo si la integrada cambia de forma incompatible |
| C. japicmp (`me.champeau.gradle.japicmp` 0.4.6) | Portal: plugin de Gradle para JApicmp, que compara bytecode | Descartada en esta revisión: compara bytecode, no la API de Kotlin, y no se probó con Kotlin 2.3. No es una alternativa verificada en funcionamiento |

Cumplimiento de la plantilla (≥ 2 alternativas por herramienta): formato tiene dos alternativas verificadas (B y C). ABI tiene una alternativa verificada (B) y una evaluada solo por su descripción (C); se registra así y no se da por probada.

## Pendiente
- Deuda de T-0.6 punto 7 resuelta en la sección «Alternativas evaluadas» de este ADR (2026-12-14).
- La discrepancia de CycloneDX (3.6.1 frente a 1.4.0) quedó resuelta en T-0.5: se usa el plugin `org.cyclonedx.bom` en 3.6.1 (`gradle/libs.versions.toml`, ADR-027).
