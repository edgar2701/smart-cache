# ADR-032: Aceptación de io.valkey:valkey-glide 2.6.0 en la verificación de dependencias
Estado: Aceptado. Decisión del mantenedor, 2026-12-16 (opción 1 de PLAN-DEFECT-001). Desde el 2026-12-21 (decisión D de PLAN.md §4, ADR-027) GLIDE se verifica solo por su suma SHA-256; la identidad de su clave sigue pendiente de contrastar antes de publicar.
Fecha: 2026-12-16

## Contexto / pregunta
El módulo `smart-cache-valkey` necesita `io.valkey:valkey-glide` 2.6.0 (PLAN V-1, V-28; `BaseClient` es parte de su API pública, M-3). ADR-027 y R-65 no tenían entrada para Glide, y PLAN-DEFECT-001 retrasó su verificación a T-6.4, lo que dejaba el esqueleto de valkey (T-R.1) sin poder compilar.

La pregunta: ¿se acepta Glide 2.6.0 con la misma política que kotlinx y lz4-java (firma verificada, identidad no contrastada) o se sigue esperando una fuente oficial de la clave?

## Alternativas evaluadas (≥ 2) y criterios
1. **Aceptar con la política de kotlinx y lz4-java** (elegida). Criterio: la firma del artefacto verifica con una clave concreta; la identidad queda registrada como riesgo aceptado hasta T-11.1.
2. **Diferir a T-6.4** (PLAN-DEFECT-001 original). Criterio: no aceptar identidades sin fuente oficial. Coste: T-R.1 queda incompleta y valkey no compila.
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
- Se acepta `io.valkey:valkey-glide` 2.6.0 con la misma política que kotlinx y lz4-java: **firma verificada, identidad no contrastada**, riesgo aceptado hasta T-11.1 (R-65). Antes de la primera publicación, el mantenedor debe contrastar la clave con una fuente oficial o confirmar de nuevo el riesgo.
- Se acepta la clave de Apache Commons como dependencia transitiva de Glide (`commons-lang3`, `commons-parent`), con identidad contrastada.
- PLAN-DEFECT-001 queda resuelto por esta decisión. Su premisa (verificación en T-6.4) se reemplaza por este ADR.
- Consecuencias en el plan: V-1 y R-65 mantienen su texto; §15 registra el estado.
- Cambiar esta decisión (por ejemplo, retirar Glide o exigir su fuente oficial) exige un ADR nuevo (§0.6).

## Entradas que se añaden a la metadata (revisión del 2026-12-16)

Además de `io.valkey:valkey-glide:2.6.0` (clave `87F51A88C7361DE5`), la regeneración añade entradas para artefactos cuyos
firmantes ya estaban en el llavero: `org.junit:junit-bom:5.13.4` (clave `FF6E2C…`) y `org.apache:apache:35` (clave `84789D24…`,
ya presente en el llavero de HEAD). Ninguna de estas claves es nueva.
