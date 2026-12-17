# Plan-defect: SingleFlight necesita kotlinx-coroutines en el núcleo (premisa de M-2 corregida; queda la cláusula de carrera)

## Cited section

PLAN §1.1 (núcleo con 4 dependencias de runtime, M-2), PLAN §6.3 (`SingleFlight`: `SupervisorJob`, `start = LAZY`,
`putIfAbsent`, dispatcher inline), PLAN §11 (fila T-2.3), PLAN §11.2 (Anexo A, `SingleFlight<V>`); ACCEPTANCE-TESTS.md,
fila UT-SINGLEFLIGHT.

## Defect

UT-SINGLEFLIGHT exige `SupervisorJob`, un *scope* y un dispatcher inline. Eso necesita `kotlinx-coroutines-core` en el
código de `smart-cache-core`. Al redactar este plan-defect se creyó que M-2 no lo incluía. **Premisa falsa**: M-2 y ADR-007
ya lo incluyen como `kotlinx-coroutines-core-jvm` (ver Resolución). Se mantiene el texto original solo como registro.

Además, el caso «una carrera perdida cancela el `Deferred` no iniciado (sin hijos vivos en el scope)» de UT-SINGLEFLIGHT
no se puede forzar desde la API del Anexo: no hay forma de provocar la carrera sin observar internos. No está cubierto.

## Evidence

- ~~`smart-cache-core/build.gradle.kts`: sin bloque `dependencies`.~~ **Superada** (commit `4c49831`): el núcleo declara
  `kotlinx-coroutines-core-jvm`.
- PLAN §1.1: «Su núcleo tiene 4 dependencias de runtime (M-2)». Correcta: la lista de M-2 ya incluye coroutines.
- ~~`InternalApi.kt`: `internal class SingleFlight<V>` sin constructor con *scope*.~~ **Superada** (commit `c4c5ec1`): el
  constructor recibe `scope: CoroutineScope`.

## Task blocked

T-R.2a: solo la cláusula de carrera perdida de UT-SINGLEFLIGHT. También T-2.3 al implementarse.

## Opciones (decisión del mantenedor)

1. **Adoptada** (ver Resolución): `kotlinx-coroutines-core-jvm` en el núcleo, sin ADR nuevo, y `SingleFlight<V>(scope)`.
2. ~~Mantener M-2 y acotar `SingleFlight` a una primitiva sin *scope* externo.~~ **Descartada**: contradice §6.3 y §9.4.

## Resolución (T-R.2a, 2026-12-16)

**Corrección de la premisa.** M-2 (PLAN §M-2) y ADR-007 (Aceptado, 2026-12-15) ya incluyen `kotlinx-coroutines-core-jvm`
en la lista cerrada, y `ModularityRules.ALLOWED_CORE_TRANSITIVE_COORDINATES` también. La afirmación de este plan-defect
y de la memoria («no está en la lista cerrada») era falsa. No hay decisión de M-2 pendiente.

**Opción 1 aplicada, sin ADR nuevo** (la dependencia ya está aprobada en M-2):
- `smart-cache-core/build.gradle.kts`: `implementation(libs.kotlinx.coroutines.core.jvm)`, con el alias nuevo del catálogo
  `kotlinx-coroutines-core-jvm` (la coordenada que nombra M-2) y `testImplementation(libs.kotlinx.coroutines.test)`
  (DM-2, ADR-009; solo test).
- Se excluye `org.jetbrains.kotlinx:kotlinx-coroutines-bom` de esa declaración. Es un artefacto solo de metadatos (sin
  JAR) que llega por el módulo de `-jvm`. Sin la exclusión, `runtimeClasspath` tendría una coordenada fuera de la lista
  y AT-M01 fallaría. M-2 y ADR-007 no cambian.
- `runtimeClasspath` de core: `kotlin-stdlib`, `org.jetbrains:annotations` y `kotlinx-coroutines-core-jvm`, todos en M-2.
  AT-M01 pasa (2 pruebas, 0 fallos).
- `SingleFlight<V>(scope: CoroutineScope)` en el Anexo A (fila `SingleFlight<V>`, dueña T-2.3). El `scope` aporta
  `SupervisorJob` y el dispatcher (§6.3, §9.4).

**Pendiente (cláusula de carrera perdida).** UT-SINGLEFLIGHT está escrita sin la cláusula «una carrera perdida cancela el
`Deferred` no iniciado». Con un único hilo de prueba la carrera no ocurre, y el Anexo no define un punto de observación.
Opciones para el mantenedor: (a) una prueba con `Dispatchers.Default` y varios llamadores concurrentes, que observe
`scope.coroutineContext[Job].children` tras la carrera (no determinista); (b) un hook `@InternalSmartCacheApi` de
observación en el Anexo; (c) aceptar que esa cláusula se verifique en T-2.3 con otra prueba. La cláusula se queda en
pendiente hasta esa decisión.

**Nota para el mantenedor:** el BOM excluido es una coordenada que ADR-007 no midió (lo midió en POM, no en metadatos
de Gradle). Si se quiere constancia formal, es una enmienda de ADR-007, no un cambio de M-2.

## Resolución de la cláusula de carrera (T-R.2a, 2026-12-16)

**Decisión: la cláusula «una carrera perdida cancela el `Deferred` no iniciado (sin hijos vivos en el scope)» pasa a IT-12
(dueño T-7.4).** Razón: el caso exige hilos reales, y PLAN §9.4 reserva IT-12 como la única prueba multi-hilo, con
`Dispatchers.Default` y sin tiempo virtual. Ninguna de las opciones (a), (b) o (c) de arriba hacía falta.

Cambios en ACCEPTANCE-TESTS.md: UT-SINGLEFLIGHT ya no tiene la cláusula, e IT-12 la tiene en su columna de resultado.
UT-SINGLEFLIGHT está escrita en rojo sin ella. No se añade ningún punto de observación al Anexo A.

## Decisión del mantenedor (2026-12-17)

Ratificada en la revisión de la PR #28: se mantiene lo decidido y aplicado en este documento, sin cambios de contenido.
