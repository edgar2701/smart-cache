# ADR-007: Modularidad M-1…M-9 y comprobaciones de build
Estado: Aceptado
Fecha: 2026-12-15

## Contexto / pregunta
PLAN §4.2 define las reglas de modularidad M-1…M-9. T-0.8a las convierte en comprobaciones de build y fija dos listas: la lista cerrada de coordenadas del núcleo (M-2) y la tabla de propietario de cada librería de integración (M-1). DM-16 y M-4 fijan además los tipos de terceros que una API pública puede exponer.

La pregunta es: ¿qué coordenadas puede tener el classpath de runtime del núcleo, quién posee cada librería de integración, y qué tipos externos puede exponer la API pública de cada módulo? Las respuestas deben salir de fuentes verificables, no de memoria.

## Alternativas evaluadas (≥ 2) y criterios
Criterios: que la lista se pueda comprobar en el build, que coincida con lo que publica Maven Central, y el coste de mantenerla.

| Opción | Decisión | Motivo |
|---|---|---|
| A. Lista cerrada de coordenadas group:name, medida en los POM oficiales de cada dependencia transitiva | **Adoptada** | Se comprueba en el build (AT-M01) y se reproduce en Maven Central. Solo hay que medir de nuevo al subir una versión. |
| B. Sin lista, solo una regla de estilo («el núcleo no debe depender de nada más») | Descartada | No se puede comprobar en el build y no detecta una dependencia transitiva nueva. |
| C. Lista con versiones exactas | Descartada | Cualquier subida de versión rompería la comprobación sin que cambie la dependencia. La regla es sobre coordenadas. |

Para la tabla de propietarios (AT-M02) se evaluó también excluir por grupo entero. Se descartó porque jackson-annotations pertenece al grupo `com.fasterxml.jackson.core`, y excluir el grupo entero dejaría sin control a jackson2. La excepción se hace por artefacto.

## Método
Todas las versiones y coordenadas salen de fuentes consultadas el 2026-12-15:
- **POM de Maven Central** (`repo1.maven.org`), con sus dependencias de compilación y de runtime no opcionales:
  - `com.github.ben-manes.caffeine:caffeine:3.3.1`: `org.jspecify:jspecify`, `com.google.errorprone:error_prone_annotations`.
  - `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0`: `org.jetbrains:annotations`, `org.jetbrains.kotlin:kotlin-stdlib`.
  - `org.slf4j:slf4j-api:2.1.0-alpha1` (la versión que devuelve `maven-metadata.xml` como release): sin dependencias directas de compilación ni de runtime. El POM padre `org.slf4j:slf4j-parent` no se inspeccionó más allá de sus dependencias declaradas.
- `tools.jackson.core:jackson-databind:3.1.9`: declara `com.fasterxml.jackson.core:jackson-annotations` como dependencia de compilación. Es la medición de la excepción de jackson3.
- **Classpath de compilación y de runtime real** del build, con `:smart-cache-<módulo>:dependencies --configuration compileClasspath` y `runtimeClasspath` para los ocho módulos publicados.
- **JAR reales** de los ocho módulos (`:smart-cache-<módulo>:jar`), listados con `java.util.jar`.
- **Clases compiladas** de cada módulo, leídas por reflexión con su classpath de runtime.
- **Copia del repo** sin módulos opcionales (AT-M16), compilada en un directorio temporal.

## Resultado
- **Classpath de runtime del núcleo hoy:** `org.jetbrains.kotlin:kotlin-stdlib:2.3.21` y `org.jetbrains:annotations:13.0`. Son las dos únicas coordenadas, y ambas están en la lista.
- **Lista cerrada del núcleo (M-2), siete coordenadas:** `org.jetbrains.kotlin:kotlin-stdlib`, `org.jetbrains:annotations`, `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm`, `com.github.ben-manes.caffeine:caffeine`, `org.slf4j:slf4j-api`, `org.jspecify:jspecify`, `com.google.errorprone:error_prone_annotations`. Las cinco últimas todavía no están declaradas en el núcleo: llegan con las tareas de Fase 2 y 3.
- **Propietarios de librerías de integración (M-1):** `io.valkey` → valkey; `com.fasterxml.jackson` → jackson2; `tools.jackson` → jackson3; `io.opentelemetry` → opentelemetry; `com.github.ben-manes.caffeine` → core; `at.yawk.lz4` → compression; `org.jetbrains.kotlinx:kotlinx-serialization` → kotlinx. Grupos compartidos: `org.jetbrains`, `org.jetbrains.kotlin`, `org.slf4j` y `org.jetbrains.kotlinx:kotlinx-coroutines`.
- **Excepción medida:** jackson3 arrastra `com.fasterxml.jackson.core:jackson-annotations`, que Jackson 3 publica bajo el grupo de Jackson 2. Se permite solo ese artefacto en jackson3. Un `jackson-databind` de jackson2 en jackson3 sigue fallando (AT-M02, NEG).
- **Compilación por módulo:** ningún módulo tiene dependencias de terceros fuera de su propiedad, salvo esa excepción. Valkey todavía no declara Glide: su librería llega en T-6.x.
- **API pública (M-4, DM-16):** cada módulo expone solo tipos de `kotlin.*`, `java.*` o propios. Los scaffolds actuales no tienen API de terceros. La lista permitida (`M4_ALLOWED_EXTERNAL_TYPES_BY_MODULE`) coincide con el plan, con una salvedad: `tools.jackson.databind.json.JsonMapper` de jackson3 sigue marcado [VERIFICAR] en PLAN M-4, porque jackson3 todavía no expone ninguna API pública.
- **JAR de los ocho módulos:** solo contienen clases bajo `io/github/edgar2701/smartcache/` y entradas de `META-INF/`. Ningún módulo trae clases de terceros.
- **Corrección tras la revisión de PR #20:** la primera versión de AT-M05 leía el JAR de test-fixtures (vacío) en lugar del JAR principal, y pasaba en vacío. Al leer el JAR correcto aparecieron los scaffolds de los ocho módulos en el paquete por defecto. Se movieron a `io.github.edgar2701.smartcache` (BASE_PKG), y el resultado de arriba corresponde a esa versión.
- **Corrección de AT-M03:** la primera versión no leía el classpath (la regex no tenía `MULTILINE`) y no veía las dependencias `compileOnly`. Ahora lee `compileClasspath` y `runtimeClasspath`, y tiene una guarda de `kotlin-stdlib` por módulo.
- **Núcleo sin módulos opcionales (M-9):** la copia compila y su build no nombra ningún opcional. Añadir una dependencia de Valkey al núcleo de la copia hace fallar el build y el error nombra `smart-cache-valkey`.

**Limitación:** la lista de transitivas es la de las versiones medidas (Caffeine 3.3.1, kotlinx 1.11.0, slf4j-api 2.1.0-alpha1). Al subir cualquiera de ellas hay que volver a medir sus POM. AT-M01 comprueba coordenadas, no versiones.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
- **Decisión:** adoptar la alternativa A. Las constantes `ALLOWED_CORE_TRANSITIVE_COORDINATES`, `THIRD_PARTY_OWNER_BY_GROUP`, `OWNERSHIP_EXCEPTIONS` y `M4_ALLOWED_EXTERNAL_TYPES_BY_MODULE` viven en `build-logic/src/main/kotlin/smartcache/buildlogic/ModularityRules.kt`.
- **PLAN M-2:** el marcador [VERIFICAR] se resuelve con las transitivas de Caffeine medidas en este ADR.
- **PLAN M-4:** el [VERIFICAR] de `JsonMapper` (jackson3) queda pendiente hasta que jackson3 tenga API pública; se comprueba entonces con AT-M03.
- **Pruebas:** AT-M01, AT-M02, AT-M03, AT-M04, AT-M05, AT-M07, AT-M11 y AT-M16 en `build-logic/src/test/kotlin/smartcache/buildlogic/`, cada una con su negativo.
- **Pendiente:** al añadir cada módulo con código, AT-M03 y AT-M02 se vuelven a ejecutar sobre él (PLAN §11.1).
