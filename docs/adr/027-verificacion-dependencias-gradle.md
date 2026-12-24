# ADR-027: Verificación de dependencias de Gradle (solo SHA-256)
Estado: Aceptado. Adaptado el 2026-12-21 (Task 1) a la decisión D de PLAN.md §4: sumas SHA-256 sin firmas PGP.
Fecha: 2026-12-11

## Contexto / pregunta
El build verifica cada dependencia y cada plugin con Gradle (`gradle/verification-metadata.xml`), y el wrapper fija `distributionSha256Sum`. La primera versión de este ADR (2026-12-11) eligió firmas PGP con un llavero local, una `<trusted-key>` por componente y SHA-256 solo para lo no firmado, con scripts para expandir la confianza y una lista de artefactos sin firma. Esa maquinaria exigía contrastar la identidad de cada firmante, y varias identidades (kotlinx, lz4-java, GLIDE, Spotless y ktlint) quedaron sin fuente oficial.

La pregunta es: ¿se mantienen las firmas PGP en la primera versión, o basta con las sumas SHA-256 hasta preparar la publicación?

## Alternativas evaluadas (≥ 2) y criterios
Criterios: que un artefacto alterado falle, que el build sea reproducible, que no haya claves ignoradas ni confianza por grupo entero, y que el mantenimiento lo pueda hacer una sola persona.

A. **Solo SHA-256, sin firmas, claves ni llavero (elegida, decisión D, 2026-12-21).** `verify-metadata` en `true`, `verify-signatures` en `false`, y una suma SHA-256 por artefacto. Un artefacto alterado después de registrado falla. Lo que no cubre: un artefacto malicioso ya publicado en el momento de generar las sumas; para eso se contrastan las sumas nuevas con las que publica Maven Central (ver Método).

B. **PGP con llavero local y `<trusted-key>` por componente (la de la primera versión).** Descartada hasta preparar la publicación: el llavero, el script de expansión y la lista de artefactos sin firma son proceso sin beneficio contrastable mientras la identidad de varios firmantes no tiene fuente oficial. El contraste de las claves de las dependencias de ejecución, hecho antes de publicar, está en el ADR-032.

C. **Dejar que Gradle descargue las claves durante la generación.** Descartada: añade `<ignored-keys>` cuando una clave no se obtiene, y AT-OS13 prohíbe esa entrada.

## Método
Entorno: macOS, JDK 21 para Gradle y el toolchain, Gradle 9.9.4 del wrapper (`distributionSha256Sum` = el `.sha256` oficial de la distribución), Kotlin Gradle plugin 2.3.21.

Generación (Task 1), en la raíz y en `build-logic`, a partir de un `verification-metadata.xml` con solo la configuración (`verify-metadata` `true`, `verify-signatures` `false`):

```
./gradlew --write-verification-metadata sha256 clean build koverXmlReport
./gradlew -p build-logic --write-verification-metadata sha256 clean build
```

`koverXmlReport` entra para que el agente y el generador de informes de Kover queden registrados. Ninguna entrada se edita a mano.

Contraste con Maven Central (2026-12-21), para todas las entradas de ambos archivos: cada suma se comparó con el `.sha256` que publica Maven Central junto al artefacto. Donde Central no publica `.sha256` (archivos más antiguos, o artefactos como `valkey-glide-2.6.0.jar`, `protobuf-java-4.36.2.jar` y `jspecify-1.0.1.jar`), se descargó el artefacto de Central y se calculó su SHA-256. Los artefactos con nombre de redirección de módulo (`clikt-jvm.jar` y similares) se compararon contra el archivo al que apunta su `.module`. Los seis artefactos que solo sirve el Gradle Plugin Portal (los marcadores de plugin de `org.jetbrains.kotlin.jvm`, `org.jetbrains.kotlin.plugin.serialization` y `org.jetbrains.kotlinx.kover`, y `org.gradle.kotlin.*`) no están en Central con el mismo contenido: se comprobó que la suma del archivo coincide con el cuerpo que sirve el portal y que el `.sha1` del portal coincide con ese mismo cuerpo.

Verificación estricta: `./gradlew clean build koverXmlReport` y `./gradlew -p build-logic clean build` en un `GRADLE_USER_HOME` vacío, que obliga a descargar y verificar todo.

## Resultado
- Raíz: sumas SHA-256 de todos los componentes del build, sin `<trusted-keys>`, `<ignored-keys>`, `<trusting>`, `<pgp>` ni `regex`. `build-logic`, lo mismo con las suyas.
- Contraste con Maven Central: sin diferencias. Las únicas sumas que no coinciden con el contenido de Central son las de los marcadores de plugin que sirve el portal, y coinciden con el portal.
- Un artefacto sin entrada, o con una suma alterada, hace fallar el build (comportamiento medido el 2026-12-11 con un repositorio local y `verify-signatures=true`; con `false` es el mismo para las sumas).
- `scripts/check-gradle-verification.sh` comprueba lo anterior y que no hay llavero; su prueba `scripts/test/test-check-gradle-verification.sh` tiene un caso negativo por regla.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
- **Decisión:** alternativa A (PLAN.md §4, decisión D). Se eliminan `gradle/verification-keyring.keys`, `build-logic/gradle/verification-keyring.keys`, `scripts/expand-gradle-trust.sh` y `docs/unsigned-dependencies.md`.
- Un cambio de versión regenera la metadata con el procedimiento de Método y repite el contraste con Central.
- La versión 0.1.0 se publica solo con sumas SHA-256 (PLAN.md §4, decisión D). La identidad de los firmantes de las dependencias de ejecución (kotlinx, GLIDE y las demás) se contrastó antes de publicar; la de GLIDE no tiene fuente oficial y el mantenedor la acepta para 0.1.0 (ADR-032).
- La primera versión de este ADR, con su tabla de huellas y sus desviaciones, está en el historial de git (`git show 71f5797:docs/adr/027-verificacion-dependencias-gradle.md`).
