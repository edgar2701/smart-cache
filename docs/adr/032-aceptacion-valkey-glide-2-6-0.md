# ADR-032: Aceptación de io.valkey:valkey-glide 2.6.0 en la verificación de dependencias
Estado: Aceptado. Decisión del mantenedor, 2026-12-16 (se acepta GLIDE sin esperar una fuente oficial de su clave). Desde el 2026-12-21 (decisión D de PLAN.md §4, ADR-027) GLIDE se verifica solo por su suma SHA-256; la identidad de su clave no está contrastada con una fuente oficial y el mantenedor aceptó de nuevo ese riesgo para 0.1.0 el 2026-12-23.
Fecha: 2026-12-16

## Contexto / pregunta
El módulo `smart-cache` (el único, decisión C de PLAN.md §4) necesita `io.valkey:valkey-glide` 2.6.0. ADR-027 y R-65 no tenían entrada para Glide, y su verificación se había retrasado a T-6.4, lo que dejaba sin poder compilar el código que lo usa.

La pregunta: ¿se acepta Glide 2.6.0 con la misma política que kotlinx y lz4-java (firma verificada, identidad no contrastada) o se sigue esperando una fuente oficial de la clave?

## Alternativas evaluadas (≥ 2) y criterios
1. **Aceptar con la política de kotlinx y lz4-java** (elegida). Criterio: la firma del artefacto verifica con una clave concreta; la identidad queda registrada como riesgo aceptado hasta T-11.1.
2. **Diferir la aceptación a T-6.4.** Criterio: no aceptar identidades sin fuente oficial. Coste: el código que usa Glide no compila hasta entonces.
3. **Esperar una fuente oficial de la clave**. Criterio: contraste total. Coste: plazo no controlable por el proyecto.

## Método
- Descarga de Maven Central: `valkey-glide-2.6.0.pom`, `.pom.asc`, `.jar` y `.jar.asc` (todos con HTTP 200). No hay `.sha256` publicado.
- Verificación de la firma del JAR con la clave cuya huella primaria es `35C59615F524874F10D96CD487F51A88C7361DE5` (ID largo `87F51A88C7361DE5`). La clave se obtuvo de un servidor público de claves.
- Búsqueda de la huella en el repositorio oficial `valkey-io/valkey-glide` (código, sin resultados) y comprobación de la ausencia de `SECURITY.md`.
- Dependencia transitiva `commons-lang3` (firmada con `2DB4F1EF0FA761ECC4EA935C86FDC7E2A11262CB`): esa clave aparece en el fichero KEYS oficial de Apache Commons, lo que sí contrasta su identidad.
- Metadata regenerada con Gradle en un `GRADLE_USER_HOME` nuevo y estrechada con `scripts/expand-gradle-trust.sh`. El diff solo añade entradas.

## Resultado (datos medidos, no opiniones)
- Firma del JAR de Glide: válida con la clave `87F51A88C7361DE5`. El UID de la clave es «Glide for Redis»; gpg la marca como no certificada.
- Identidad de la clave de Glide: **no contrastada** (ninguna fuente oficial de Valkey o Amazon publica la huella).
- Identidad de la clave de Apache Commons: **contrastada** en el fichero KEYS oficial del proyecto.
- Verificación estricta de Gradle con un `GRADLE_USER_HOME` nuevo: pasa. AT-OS13 (`check-gradle-verification.sh`): OK.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
- Se acepta `io.valkey:valkey-glide` 2.6.0 con la misma política que kotlinx y lz4-java: **firma verificada, identidad no contrastada**, riesgo aceptado hasta T-11.1 (R-65). Antes de la primera publicación, el mantenedor debe contrastar la clave con una fuente oficial o confirmar de nuevo el riesgo: lo confirmó para 0.1.0 el 2026-12-23.
- Se acepta la clave de Apache Commons como dependencia transitiva de Glide (`commons-lang3`, `commons-parent`), con identidad contrastada.
- La verificación de Glide ya no espera a T-6.4: la reemplaza este ADR.
- Consecuencias en el plan: V-1 y R-65 mantienen su texto; §15 registra el estado.
- Cambiar esta decisión (por ejemplo, retirar Glide o exigir su fuente oficial) exige un ADR nuevo (§0.6).

## Entradas que se añaden a la metadata (revisión del 2026-12-16)

Además de `io.valkey:valkey-glide:2.6.0` (clave `87F51A88C7361DE5`), la regeneración añade entradas para artefactos cuyos
firmantes ya estaban en el llavero: `org.junit:junit-bom:5.13.4` (clave `FF6E2C…`) y `org.apache:apache:35` (clave `84789D24…`,
ya presente en el llavero de HEAD). Ninguna de estas claves es nueva.

## Contraste de los firmantes de las dependencias de ejecución (2026-12-23, tarea 9)

La decisión de arriba no cambia (ver el final). Medido: firma `.asc` de Maven Central de cada dependencia de `runtimeClasspath`, verificada con `gpg --verify` en un `GNUPGHOME` temporal; la huella primaria de la tabla se compara con la que publica la fuente.

| Dependencia | Huella primaria | Fuente de la huella | Resultado |
|---|---|---|---|
| `kotlin-stdlib` 2.3.21 | `2FBA29D08D2E25EE84C132C30729A0AFF8999A87` | [Seguridad de Kotlin](https://kotlinlang.org/docs/security.html) | Contrastada |
| `kotlinx-coroutines-core-jvm` 1.11.0 y `kotlinx-serialization` 1.11.0 (`core`, `protobuf`, `bom`) | `BC900CD2FC9A9D906ECBA48BE3822B59020A349D` | [Seguridad de Kotlin](https://kotlinlang.org/docs/security.html) | Contrastada |
| `org.jetbrains:annotations` 23.0.0 | `B46DC71E03FEEB7F89D1F2491F7A8F87B9D8F501` | [`KEYS` de java-annotations](https://github.com/JetBrains/java-annotations/blob/master/KEYS) | Contrastada |
| `commons-lang3` 3.20.0 | `2DB4F1EF0FA761ECC4EA935C86FDC7E2A11262CB` | [`KEYS` de Apache Commons](https://downloads.apache.org/commons/KEYS) | Contrastada |
| `error_prone_annotations` 2.50.0 | `EE0CA873074092F806F59B65D364ABAA39A47320` | [`KEYS.txt` de Error Prone](https://github.com/google/error-prone/blob/master/KEYS.txt) | Contrastada |
| `caffeine` 3.3.1 | `635EE627345F3C1DD422B2E207D3516820BCF6B1` | Claves de la [cuenta del autor en GitHub](https://github.com/ben-manes.gpg) | Coincide; la fuente es la cuenta personal del autor, no un documento del proyecto |
| `jspecify` 1.0.1 | `41CD49B4EF5876F9E9F691DABAC30622339994C4` | Claves de la [cuenta de GitHub](https://github.com/cpovirk.gpg) de quien firma | Coincide; la fuente es una cuenta personal, no un documento del proyecto |
| `valkey-glide` 2.6.0 | `35C59615F524874F10D96CD487F51A88C7361DE5` | Ninguna publicación oficial de Valkey o Amazon | **No contrastada** |

Sobre GLIDE, lo único medido además de la firma válida:
- [keys.openpgp.org](https://keys.openpgp.org) devuelve esta clave al buscar por la dirección de su identidad, `glide-for-redis` en el dominio de Amazon. Ese servidor solo asocia una dirección a una clave después de que quien recibe su correo lo confirme. Es un indicio, no una huella publicada por el proyecto.
- El JAR y el POM de 2.6.0, y el JAR de 2.7.0, van firmados con la misma clave.
- La búsqueda de la huella en GitHub y en la web no dio ninguna publicación oficial. La clave no está en el servidor de claves de Ubuntu.

**Decisión del mantenedor (2026-12-23):** se acepta de nuevo, para 0.1.0, la identidad no contrastada de la clave de GLIDE 2.6.0. Además, se pedirá a los mantenedores de GLIDE que publiquen la huella en una fuente oficial: la petición, una *issue* pública, está redactada y **todavía no publicada**. La publicación de 0.1.0 no espera a la respuesta.
