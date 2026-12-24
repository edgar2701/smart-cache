# ADR-007: Comprobaciones de build del repositorio
Estado: Aceptado. Adaptado el 2026-12-21 (Task 1): el plan tiene un solo módulo y esta decisión se reduce a lo que sigue vigente.
Fecha: 2026-12-15

## Contexto / pregunta
Este ADR nació con reglas de modularidad para ocho módulos y un BOM: lista cerrada de coordenadas del núcleo, tabla de propietario de cada librería de integración, tipos de terceros permitidos en cada API pública, paquetes de los JAR y una copia del repo sin módulos opcionales. El plan actual (PLAN.md §4, decisión C) tiene **un solo módulo**, `smart-cache`, que depende directamente de Caffeine, kotlinx.serialization, kotlinx.coroutines y GLIDE. Esas reglas vigilaban una estructura que ya no existe.

La pregunta es: ¿qué comprobaciones de build del repositorio siguen justificadas con un solo módulo, y de dónde sale cada una?

## Alternativas evaluadas (≥ 2) y criterios
Criterios: que la comprobación se ejecute en el build o en CI, que falle ante un fixture negativo y que su coste de mantenimiento sea bajo.

| Opción | Decisión | Motivo |
|---|---|---|
| A. Conservar solo las comprobaciones que no dependen de la estructura multimódulo: cabecera SPDX (AT-OS02), matriz de CI (AT-OS08), seguridad de los workflows (AT-OS09), higiene de datos personales (AT-OS10) y nivel de bytecode (AT-M09) | **Adoptada** | Cada una tiene su fixture negativo y sigue protegiendo al repositorio con un módulo. |
| B. Conservar también las reglas de modularidad (AT-M01…M16) adaptadas a un módulo | Descartada | La API pública del único módulo la vigila el volcado ABI (`checkKotlinAbi`, parte de `check`). La lista de dependencias de ejecución la fija el catálogo de versiones y la verificación de dependencias (ADR-027). Las reglas por módulo ya no tienen nada que separar. |
| C. No conservar ninguna regla de build | Descartada | El encabezado de licencia, los permisos de los workflows y la higiene de datos personales no los cubre ninguna otra herramienta. |

## Método
- Las reglas viven en `build-logic/src/main/kotlin/smartcache/buildlogic/` (`SourceHeaderRules`, `WorkflowRules`, `HygieneRules`) y sus pruebas en `build-logic/src/test/kotlin/smartcache/buildlogic/`, cada una con su prueba negativa.
- AT-M09 lee las clases compiladas de `smart-cache` y comprueba que todas son bytecode de Java 11 (versión de clase 55). La tarea `test` de `build-logic` compila antes el módulo (`compileModuleForBytecodeTest`): no hay un paso previo que recordar.
- Las pruebas se ejecutan con `./gradlew -p build-logic cleanTest test`, en el job `ci` del workflow.

## Resultado
- Quedan cinco comprobaciones: AT-OS02, AT-OS08, AT-OS09, AT-OS10 y AT-M09.
- Se eliminan AT-M01, AT-M02, AT-M03, AT-M04, AT-M05, AT-M06, AT-M07, AT-M08, AT-M10, AT-M11, AT-M12, AT-M16, AT-S01, la comprobación de consumo desde Kotlin 2.3 y las pruebas de estructura de módulos y de calidad de herramientas, junto con sus reglas (`ModularityRules`, `PomRules`) y los plugins de tamaño del JAR y de pruebas en rojo.
- La lista de coordenadas transitivas medida en la versión original de este ADR (Caffeine 3.3.1, kotlinx.coroutines 1.11.0) queda en el historial de git; la vigente es la de `gradle/verification-metadata.xml`.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
- **Decisión:** alternativa A.
- **PLAN §4, decisión C y §6:** un solo módulo; las reglas de varios módulos se eliminan en la tarea 1.
- **Pendiente:** si algún día se separan módulos (decisión C lo permite), las reglas de propiedad de dependencias y de API pública se recuperan del historial de git y se adaptan.
