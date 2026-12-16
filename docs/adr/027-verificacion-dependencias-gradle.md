# ADR-027: Verificación de dependencias de Gradle (SHA-256 y PGP)
Estado: Aceptado. La condición del 2026-12-11 (R-28 con el JAR propio, Decisión punto 4) se cumplió en T-0.6 con AT-M15 (2026-12-14). El contraste de las huellas de kotlinx y lz4-java sigue pendiente (R-65); no es condición de este ADR.
Fecha: 2026-12-11

## Contexto / pregunta
T-0.5 (PLAN.md §11) fija las versiones en `gradle/libs.versions.toml`, genera el wrapper con `distributionSha256Sum` y deja la verificación de dependencias y plugins en modo estricto (AT-OS13). Quedan tres preguntas abiertas que el plan marca como **[VERIFICAR]**:

1. ¿Qué hace Gradle con `verify-signatures=true` cuando un artefacto no tiene firma: falla, avisa o lo acepta por SHA-256?
2. ¿Se consume el build desde Kotlin 2.3 (R-28), en lugar de Kotlin 2.4?
3. ¿Qué versión de `assertThrows` reificado y de CycloneDX se usa (PLAN §9.1, §14 DM-42)?

## Alternativas evaluadas (≥ 2) y criterios
Criterios: que un artefacto alterado falle, que el build sea reproducible, que no haya claves ignoradas (AT-OS13 lo prohíbe) y que no se publiquen datos personales (AT-OS10).

A. **Solo SHA-256** (sin `verify-signatures`). Descartada: no comprueba la firma del autor, y AT-OS13 exige `verify-signatures=true`.

B. **PGP con llavero local y `<trusted-key>` por componente, SHA-256 solo para lo no firmado (elegida).** `gradle/verification-metadata.xml` con `verify-metadata` y `verify-signatures` en `true`; las claves públicas de los firmantes van en `gradle/verification-keyring.keys`; cada componente firmado lleva una `<trusted-key>` propia (`group`, `name`, `version`); los artefactos sin firma publicada se aceptan por SHA-256 y figuran en `docs/unsigned-dependencies.md`.

C. **Dejar que Gradle descargue las claves durante la generación.** Descartada: en la primera generación, Gradle no obtuvo 11 claves y añadió `<ignored-keys>` de forma automática; AT-OS13 prohíbe esa entrada.

D. **Aceptar `<ignored-keys>` como estado por defecto de Gradle.** Descartada por AT-OS13.

## Método
Entorno: macOS (Darwin), JDK 21 (OpenJDK 21.0.13 de Homebrew) para el toolchain y para el propio Gradle, Gradle 9.9.4 en el wrapper, Kotlin Gradle plugin 2.3.21. Sin Valkey (no aplica a T-0.5).

Consulta de versiones del 2026-12-11 contra Maven Central (`maven-metadata.xml`) y el Gradle Plugin Portal (marcadores de plugin). Para cada versión elegida se comprobó que el POM o el JAR existe. Versiones descartadas y motivo:

| Componente | Versión elegida | Fuente | Nota |
|---|---|---|---|
| Gradle (wrapper) | 9.9.4 | Versión estable actual según la API de versiones oficial de Gradle | SHA-256 del ZIP descargado = `.sha256` oficial (`b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b`). Generado con Gradle 9.9.2 del sistema: `gradle wrapper --gradle-version 9.9.4 --gradle-distribution-sha256-sum …` |
| Kotlin (plugin, stdlib) | 2.3.21 | Maven Central y portal | Última 2.3.x estable. 2.3.21-RC y 2.3.21-RC2 no se usan. 2.5.0 existe y queda fuera de R-28 |
| kotlinx-coroutines-core y -test | 1.11.0 | Maven Central | DM-2: el test tiene la misma versión que el core. Se descarta 1.10.2 (última de la línea 1.10) para evitar mezclar versiones; V-7 ya vio 1.11.0 como estable |
| kotlinx-serialization-json y -protobuf | 1.11.0 | V-26 | Existe 1.13.0; no se adopta porque V-26 mide 1.11.0 y el plan lo fija |
| lz4-java | 1.15.0 | V-23 | Última estable |
| Jackson 2 (databind, module-kotlin) | 2.21.9 | Maven Central | Último parche de la línea LTS 2.21 (DM-13). 2.23.0 no es LTS |
| Jackson 3 (databind, module-kotlin) | 3.1.9 | Maven Central | Último parche de la línea LTS 3.1 (DM-13). 3.3.0 no es LTS |
| OpenTelemetry API | 1.68.0 | Maven Central | DM-13 exige ≥ 1.40 |
| JUnit Jupiter, BOM | 5.14.5 | Maven Central | DM-4 (línea 5.14.x) |
| junit-platform-launcher | 1.14.5 | Maven Central | Plataforma que corresponde a JUnit 5.14.5 |
| mockk | 1.14.13 | Maven Central | Última estable; V-7 registra 1.14.12 |
| Spotless (plugin `com.diffplug.spotless`) | 8.12.0 | Maven Central y portal | DM-3 |
| ktlint (`com.pinterest.ktlint:ktlint-cli`) | 1.8.0 | Maven Central | Lo usa Spotless. No se añade el plugin `org.jlleitschuh` (ver Desviaciones) |
| Kover (plugin `org.jetbrains.kotlinx.kover`) | 0.9.11 | Maven Central y portal | |
| CycloneDX (plugin `org.cyclonedx.bom`) | 3.6.1 | Gradle Plugin Portal | Resuelve la discrepancia del plan: el artefacto `org.cyclonedx:cyclonedx-gradle-plugin` de Maven Central está en la serie 1.4.0 y no se usa |

Generación de la metadata (T-0.6): partir de un `verification-metadata.xml` con solo la configuración; `./gradlew --write-verification-metadata pgp,sha256 help --rerun-tasks` en un `GRADLE_USER_HOME` nuevo, con una sonda temporal, no versionada, que resuelve en la configuración todas las librerías del catálogo para que entren en la caché; después `scripts/expand-gradle-trust.sh` sustituye cada entrada por grupo que escribe Gradle (`regex="true"` o solo `group`) por una `<trusted-key>` por componente, con `group`, `name` y `version`. El script lee el firmante de cada `.asc` de la caché y calcula la huella de esa clave desde el llavero (SHA-256 no interviene). Gradle compara la huella de la clave que firmó, que es la subclave cuando firma una subclave, y no la de la clave primaria; por eso la entrada lleva la del firmante. Ninguna entrada se edita a mano. Las claves públicas se obtuvieron por ID largo de servidores de claves públicos, se importaron con gpg y se guardaron sin identidades (UID), de modo que el llavero no contiene datos personales.

Spike (`[VERIFICAR]` de T-0.5): en un directorio temporal fuera del repositorio se creó un repositorio Maven local con un artefacto `com.example:unsigned:1.0` sin `.asc`, y un proyecto Gradle 9.9.4 desechable con `verify-metadata=true` y `verify-signatures=true`. Se ejecutó `resolve` de ese artefacto con tres metadatas:

- A: entrada SHA-256 correcta, sin firma.
- A′: entrada SHA-256 con un valor incorrecto.
- B: sin entrada para el artefacto.

Comprobación R-28: se compiló un fuente de prueba con `languageVersion` y `apiVersion` = 2.3 y verificación activa, contra los JAR reales de `libs.versions.toml`: kotlinx-coroutines-core 1.11.0, kotlinx-serialization-json y -protobuf 1.11.0 (con `ProtoBuf` y `@OptIn`), lz4-java 1.15.0, jackson-module-kotlin 2.21.9 y 3.1.9, opentelemetry-api 1.68.0.

Comprobación `assertThrows` reificado: se compilaron `assertThrowsReified` (wrapper inline reificado de `Assertions.assertThrows`) y `assertThrowsSuspend` (forma del Anexo A, con bloque `suspend`) contra junit-jupiter-api 5.14.5 y Kotlin 2.3.21.

## Resultado
Spike (comportamiento de Gradle con `verify-signatures=true`):

| Caso | Resultado |
|---|---|
| A: artefacto sin firma y entrada SHA-256 correcta | **Acepta** por SHA-256, sin aviso |
| A′: SHA-256 incorrecto | **Falla** (`Dependency verification failed`) |
| B: artefacto sin entrada | **Falla** (`Dependency verification failed`) |

El comportamiento coincide con el plan: un artefacto sin firma se acepta solo por SHA-256. Caso observado en el proyecto real: un artefacto con `.asc` cuya clave no está en el llavero ni se puede descargar **falla** (`Key … couldn't be found in local key file or remote key servers`). Gradle no lo acepta por SHA-256 en ese caso, y por eso las claves se incluyen en el llavero.

Metadata de T-0.5 (superada): 205 componentes, 333 artefactos con SHA-256, 8 entradas `regex="true"`. De esas 333 entradas SHA-256, 317 llevaban `reason="A key couldn't be downloaded"` y 11 `reason="Artifact is not signed"`: Gradle las escribió porque no pudo verificar la firma, no por diseño.

Metadata final de T-0.6 (regenerada con Spotless, ktlint y Kover, 2026-12-14): raíz (`gradle/verification-metadata.xml`, 438 líneas) con 329 `<trusted-key>` (group, name y version), 0 `regex` y 0 `<ignored-keys>`, y 18 componentes en `<components>`: 9 con SHA-256 y el resto con su `<trusted-key>` propia, que el comprobador AT-OS13 verifica. Metadata de `build-logic` (`build-logic/gradle/verification-metadata.xml`, 96 líneas): 81 `<trusted-key>`, 0 `regex` y 0 `<ignored-keys>`. Ambas incluyen la clave de firma de Gradle, contrastada en la página oficial de claves de Gradle. Los artefactos sin firma publicada, en `docs/unsigned-dependencies.md`. Los componentes firmados sin SHA-256 no aparecen en `<components>`: su cobertura la verifica el build estricto (`./gradlew help`, en CI).

Artefactos sin firma publicada (comprobado con petición `HEAD` al `.asc` del nombre canónico en Maven Central y en el Gradle Plugin Portal, 2026-12-11): 8 archivos de 5 coordenadas, listados en `docs/unsigned-dependencies.md`. Ocho artefactos que tenían otro nombre en la metadata sí tienen `.asc` con su nombre canónico y se verifican por firma.

Verificación de build:
- `./gradlew help` con verificación activa, en un `GRADLE_USER_HOME` nuevo, con la metadata final de T-0.6: BUILD SUCCESSFUL. Con la sonda temporal que resuelve el catálogo (69 archivos), también.
- Con la sonda y `--rerun-tasks`: BUILD SUCCESSFUL. Con un SHA-256 de `jackson-databind` 2.21.9 alterado: falla, lo que demuestra que la verificación de las librerías está activa.
- R-28 (consumo desde Kotlin 2.3 de las librerías del catálogo): compila. **Verificado en T-0.6** (AT-M15, 2026-12-14): un consumidor con Kotlin 2.3.21 compila contra el JAR de `smart-cache-core`. `CoreScaffold` es público para ello; es un placeholder hasta T-1.x.
- `assertThrows` reificado: compila con JUnit 5.14.5 y Kotlin 2.3.21. El comportamiento en ejecución se prueba en T-R.1.

## Contraste de huellas críticas (T-0.6, paso 4; 2026-12-14)
Qué hay en `gradle/verification-keyring.keys` y de dónde viene: 119 IDs de clave (primarias y subclaves) de 56 claves públicas, obtenidas en T-0.5 de servidores de claves públicos por ID largo y sin identidades (UID). T-0.6 no añade ni cambia ninguna clave del llavero.

Huellas que firman los grupos críticos de PLAN §11 y resultado del contraste:

| Grupo | Huella (trusted-key) | Fuentes oficiales consultadas (2026-12-14) | Resultado |
|---|---|---|---|
| Gradle (distribución) | No es una clave del catálogo: la distribución se fija con `distributionSha256Sum` | SHA-256 del ZIP contra el `.sha256` oficial (ya en ADR-027, Resultado) | Contrastado por SHA-256, no por huella de clave |
| Gradle (`org.gradle.*`, clave de firma) | Primaria `EA96F38569C044AAEF7FCF732887F479B0B9771A`; subclave de firma `F3FF33E96F18AA62DD580F9651FBF517CE6D6B80` (ID `51FBF517CE6D6B80`), que firma `org.gradle.kotlin:gradle-kotlin-dsl-plugins:6.7.13` | la página oficial de claves de Gradle publica la clave actual con esa huella, usada para las publicaciones `org.gradle.*` (Maven Central, Plugin Portal y distribuciones). Obtenida de un servidor público de claves por ID largo y guardada sin UID en `build-logic/gradle/verification-keyring.keys` | **Contrastada** (primaria y subclave) |
| JetBrains (`org.jetbrains`, `org.jetbrains.intellij.deps`) | `33FD4BFD33554634053D73C0C2148900BCD3C2AF` (subclave de firma; primaria `B46DC71E03FEEB7F89D1F2491F7A8F87B9D8F501`) | la lista oficial de claves de JetBrains (sitio de descargas), enlazada desde el verificador oficial `github.com/JetBrains/download-pgp-verifier` (su clave maestra embebida en `JetBrainsPgpConstants.kt` coincide con la primaria). Lista la identidad de descargas de JetBrains, con subclaves de firma | **Contrastada** para 4 entradas: `org.jetbrains:annotations:23.0.0`, `org.jetbrains.intellij.deps:coverage-report:1.0.25`, `…:intellij-coverage-agent:1.0.765` y `…:intellij-coverage-reporter:1.0.765`. Las entradas de `org.jetbrains` con otras claves no están en ese listado |
| Kotlin (`org.jetbrains.kotlin`) | Primaria `2FBA29D08D2E25EE84C132C30729A0AFF8999A87` (identidad `kt-a` de JetBrains, RSA 3072). Subclave de firma `6F538074CCEBF35F28AF9B066A0975F8B1127B83`, usada por las 47 entradas de la metadata | `https://kotlinlang.org/docs/security.html`: publica la primaria 2FBA… como clave con la que se firman las releases en Maven Central. En el llavero, la subclave 6F53… tiene una firma de vinculación emitida por la primaria 2FBA…; se comprobó la estructura de los paquetes, no la firma criptográfica | **Contrastada** (primaria y subclave) |
| kotlinx (`org.jetbrains.kotlinx`) | Subclave de firma `E7DC75FC24FB3C8DFE8086AD3D5839A2262CBBFB`; primaria `BC900CD2FC9A9D906ECBA48BE3822B59020A349D` | la lista oficial de claves de JetBrains: no figura. READMEs de kotlinx.coroutines y kotlinx.serialization en GitHub: sin claves. Búsqueda web sin resultado oficial. Servidor público de claves (consultado 2026-12-15): la primaria lleva UID «Kotlin Libraries Release» (correo omitido) y la subclave `E7DC75FC…` es de firma. La firma de `kotlinx-coroutines-bom-1.11.0.pom.asc` de Maven Central (emisor `3D5839A2262CBBFB`) es válida con esas claves | **Firma verificada; identidad no contrastada** (falta fuente del publicador) |
| lz4-java (`at.yawk.lz4`) | Subclave de firma `C5D9B9B0683DBD130CA4B8C7BF3FE5E70418D06D`; primaria `03E427B088EE7D454D1DDF4CEF470EC23A40A3B5` | README de lz4/lz4-java: sin claves. Claves GPG de GitHub de los mantenedores `jpountz` y `yawkat`: no publicadas (`github.com/<usuario>.gpg` vacío). La clave `B5690EEE…` que se citaba como firma de commits es la de GitHub (identidad web-flow de GitHub), no de un mantenedor: no vincula al publicador. El README de lz4/lz4-java indica que el proyecto oficial está descontinuado y que la fork activa es `github.com/yawkat/lz4-java`; en ella y en `lz4/lz4-java` no hay tags firmados, ni claves ni huellas en el árbol, y las firmas de commits son de GitHub. En kotlinx.coroutines el árbol y el historial tampoco publican claves; `buildSrc/.../pub-conventions.gradle.kts` solo activa el plugin `signing` sin indicar clave, y el workflow de publicación de la fork usa el secreto `GPG_KEY`. Búsqueda web sin resultado oficial. Servidor público de claves (consultado 2026-12-15): la primaria lleva UID con el nombre del mantenedor (correo omitido) y la subclave `C5D9B9B0…` es de firma; otro servidor público de claves no la tiene. La firma de `lz4-java-1.15.0.pom.asc` de Maven Central (emisor `BF3FE5E70418D06D`) es válida con esas claves | **Firma verificada; identidad no contrastada** (falta fuente del publicador) |
| Valkey/glide 2.6.0 | Incorporado el 2026-12-16 por decisión del mantenedor (opción 1). Firma `.asc` del POM y del JAR en Maven Central, verificada con la clave `87F51A88C7361DE5` (primaria `35C59615F524874F10D96CD487F51A88C7361DE5`, UID «Glide for Redis») | Sin fuente oficial: el repo `valkey-io/valkey-glide` no publica la huella (búsqueda sin resultados, 2026-12-16) | **Firma verificada; identidad no contrastada** (riesgo aceptado hasta T-11.1, R-65) |
| Apache Commons (`org.apache.commons`, dependencia transitiva de Glide) | Primaria `2DB4F1EF0FA761ECC4EA935C86FDC7E2A11262CB` (`commons-lang3`, `commons-parent`) | el fichero KEYS oficial del proyecto Apache Commons contiene la clave (comprobado 2026-12-16) | **Contrastada** (fuente oficial del proyecto) |
| Caffeine | No está en el catálogo ni en la metadata (comprobado 2026-12-14) | — | No aplica: no hay clave que contrastar |

Consecuencia: el paso 4 no se cumple del todo: se contrastan las claves de JetBrains (4 entradas), Kotlin (47 entradas) y Gradle (la clave de `build-logic`); kotlinx y lz4 siguen sin fuente oficial. Las firmas de sus POM sí verifican: con las claves del servidor público (2026-12-15) el `.asc` de kotlinx da «Good signature» y el de lz4 también; una copia del POM de lz4 alterada da «BAD signature». Esto prueba que el artefacto lo firmó esa clave. No prueba que la clave sea del publicador: los UID los declara quien sube la clave al servidor, y `gpg` no los certifica. Esa identidad queda pendiente (paso 4 y R-65), no resuelta. **Decisión del mantenedor (2026-12-15): riesgo aceptado para kotlinx y lz4-java hasta T-11.1; revisión obligatoria antes de la primera publicación.** Búsqueda de fuente del publicador (2026-12-15): `kotlinlang.org/docs/security.html` lista solo la clave `identidad `kt-a` de JetBrains` (`2FBA…`) para las releases en Maven Central; la lista oficial de claves de JetBrains no contiene `BC900CD2…` ni `03E427B0…`; las páginas de seguridad de kotlinx.coroutines y lz4-java, y el README de lz4-java, no publican claves. Además, el llavero del repo no lleva UID, así que `gpg` no puede importarlo; Gradle lo lee sin problema. El paso 4 queda con riesgo aceptado (2026-12-15), así que no bloquea el cierre de T-0.6 (PLAN T-0.6, paso 4). Las tres huellas críticas se usan con la confianza que dio su obtención por servidor de claves (riesgo R-65). Firmantes nuevos de T-0.6 para las herramientas de build: Spotless (`2820DE9F…`) y ktlint (`ADBC987D…`), ambos del llavero de T-0.5 y sin fuente oficial (README y política de seguridad revisados el 2026-12-15); se registran en R-65 con riesgo aceptado hasta el final del proyecto (decisión del mantenedor, 2026-12-15). Pendiente para más adelante, sin bloquear el resto de T-0.6: buscar una fuente oficial por proyecto (página de releases firmadas, documentación de firma del proyecto o un canal que el mantenedor de cada proyecto publique) o una decisión del mantenedor de aceptar el riesgo con fecha.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
Decisión: opción B. Versiones de la tabla anterior. Gradle 9.9.4 con `distributionSha256Sum`. Kotlin 2.3.21 con `languageVersion` y `apiVersion` 2.3. Verificación estricta con llavero local.

Consecuencias:
1. PLAN §11 (T-0.5), §9.1 y §14: DM-4 (JUnit 5.14.5), DM-13 (Jackson 2.21.9, Jackson 3.1.9 y OpenTelemetry 1.68.0 cumplen los mínimos), DM-42 (CycloneDX 3.6.1 por `org.cyclonedx.bom`).
2. R-33: `at.yawk.lz4:lz4-java` 1.15.0 está fijado y su firma se verifica.
3. Cualquier cambio de versión regenera `gradle/verification-metadata.xml` con el procedimiento de Método, en un home nuevo, y repite la comprobación de firmas.
4. **Cumplido en T-0.6** (2026-12-14, AT-M15). Antes, **aceptado de forma condicional** (decisión del mantenedor, 2026-12-11). El punto R-28 para el JAR propio se verifica empíricamente en T-0.6, con un consumidor Kotlin 2.3 que use el JAR, cuando exista el módulo. **Tarea responsable: T-0.6.** Es la única excepción a la DoD §0.10.5 registrada en T-0.5 y se aprueba para no bloquear el cierre de T-0.5.
5. **Aplazamiento a T-0.6 (registrado como desviación del plan):** (a) **hecho en PR #15**: eliminar las `regex="true"`. Con las claves ya en el llavero, Gradle genera desde cero `<trusted-key>` para los artefactos firmados y SHA-256 solo para los no firmados, pero escribe él mismo entradas `regex="true"`; T-0.6 las expande a una `<trusted-key>` por componente con un script versionado y probado, sin editar a mano (quitarlas sin expandir hace fallar 62 artefactos); (b) **hecho en PR #15**: regenerar `gradle/verification-metadata.xml` completa desde cero (`pgp,sha256`, `GRADLE_USER_HOME` nuevo, `--rerun-tasks`) y comprobar que `./gradlew help` pasa en modo estricto, incluidos los POM de marcadores de plugin (en una medición fallaron 6; causa sin determinar); (c) **pendiente**: alinear `kotlin-stdlib` 2.3.20 con el plugin 2.3.21. Las regex se eliminaron en PR #15 (ver Desviación 2).

Desviaciones y puntos para el mantenedor:
1. **Claves obtenidas de servidores de claves públicos, no contrastadas** (riesgo aceptado por el mantenedor, 2026-12-11, opción b). Las 56 huellas de `trusted-keys` se aceptan tal cual para T-0.5. No se han contrastado con las páginas oficiales de cada proyecto. **Críticas para contraste manual** (en T-0.6 o en T-11.1, antes de publicar): Gradle, Kotlin (`org.jetbrains.kotlin`, `org.jetbrains.kotlinx`, `org.jetbrains`), kotlinx (`org.jetbrains.kotlinx`), Valkey/glide (`at.yawk.lz4` y cualquier coordenada de glide o valkey que entre en el catálogo) y Caffeine (`com.github.ben-manes`, cuando entre en el catálogo). No bloquea el cierre de T-0.5. **Estado 2026-12-14:** contrastadas JetBrains, Kotlin y Gradle (ver «Contraste de huellas críticas»); pendientes kotlinx y lz4-java.
2. **Entradas `regex="true"` (8): mantenidas en T-0.5. Eliminadas en T-0.6 (ver Método).** Gradle las genera para los grupos de Apache, FasterXML, Squareup, JetBrains, JUnit y ajalt (`<trusting>` y `<trusted-key>`). Intentar quitarlas en T-0.5 hace fallar `./gradlew help`: con `verify-signatures=true`, Gradle comprueba la firma remota de cada artefacto firmado aunque no tenga `<pgp>` en la metadata. Fallan 81 artefactos del classpath de plugins (48 componentes), que solo estaban aceptados por 6 claves de grupos enteros (`3D12CA2A` fasterxml/jackson/woodstox, `66B50994` squareup, `9EB80E92` apache, `3A387D43` apache maven, `C2148900` jetbrains intellij deps, `85911F42` junit). **Tarea responsable: T-0.6**, junto con la regeneración completa de la metadata (Desviación 3).
   - **Riesgo superado en PR #15:** la confianza ya no es por grupo entero, sino por componente (una `<trusted-key>` con group, name y version). Antes: confianza en grupos enteros (Apache, FasterXML, Squareup, JetBrains, JUnit).
   - (Superado en PR #15.) Las entradas de grupo y `trusting` sin `name`/`version` ya no existen: la metadata final no tiene `<trusted-key>` sin `name` ni `<trusting>` sin `regex`.
   - (Superado en PR #15.) El comprobador AT-OS13 rechaza cualquier `regex="true"` (AT-OS16) y compara firmantes por sufijo exacto.
   - Revisión de seguridad de T-0.5 (2026-12-11): APROBADO CON CONDICIONES. Estado 2026-12-14: (1) **cumplida** en PR #15 (regex eliminadas, metadata regenerada); (2) **parcial** (JetBrains, Kotlin y Gradle contrastados; kotlinx y lz4-java pendientes; T-0.6 o T-11.1); (3) **pendiente** (R-28 con el JAR propio, punto 4 de esta Decisión).
3. **Sonda temporal**: la metadata se generó con una tarea que copia las librerías del catálogo, retirada después. Kover, Spotless y CycloneDX figuran como componentes en la metadata, pero no se ejecutan en T-0.5 y su cobertura era por SHA-256 de último recurso, no por firma. T-0.6 la regeneró desde cero en PR #15 (Decisión, punto 5); la sonda de T-0.6 también se retiró.
4. **(Superada por la regeneración de T-0.6.)** **Cinco POM sin `<sha256>`**: Gradle los registró solo con `<pgp>`. Se añadió su SHA-256 calculado sobre el archivo de la caché de Gradle, comparado con el mismo POM de Maven Central (coinciden). El atributo `origin` lo indica.
5. **(Superada por la regeneración de T-0.6.)** **Seis `trusted-key` por grupo añadidas a mano**: las firmas de esas seis entradas usan claves que Gradle no declaraba en `trusted-keys`. Se declaran con el grupo del componente que firman.
6. **`gradle/verification-keyring.keys`** no figura en el plan. Es el mecanismo que Gradle usa para resolver claves sin red; sin él, las firmas quedan sin comprobar.
7. **ktlint** entra por Spotless (`ktlint-cli` 1.8.0) y no con el plugin `org.jlleitschuh`, que el plan no nombra.
8. **Alineación de Kotlin stdlib (pendiente, paso 6 de T-0.6)**: `kotlinx-coroutines` 1.11.0 pide `kotlin-stdlib` 2.2.20 y el grafo resuelve 2.3.20. Debe alinearse con el plugin 2.3.21 en el grafo de los módulos. El classpath de plugins trae además `kotlin-stdlib` 2.4.21 por dependencias transitivas (sin tratar).
9. **`spikes/` y `examples/`** no existen; sus comprobaciones condicionales no aplican todavía.
