# Plan-defect: LocalCache y SingleFlight sin contrato suficiente para sus pruebas

## Cited section

PLAN §11.2 (Anexo A, filas `LocalCache` y `SingleFlight<V>`), PLAN §11 (filas T-2.2 y T-2.3); ACCEPTANCE-TESTS.md, filas
UT-LOCALCACHE y UT-SINGLEFLIGHT.

## Defect

- **UT-LOCALCACHE** exige "ticker inyectado", "peso leído de `L1Entry.weight`" y `cleanUp()`. El Anexo solo declara la
  interfaz `LocalCache`. No hay tipo de ticker ni fábrica de la implementación Caffeine, así que la prueba no puede
  construir el objeto que debe probar.
- **UT-SINGLEFLIGHT** exige `SupervisorJob`, un *scope* y un dispatcher inline. El Anexo declara `SingleFlight<V>` con
  `join` y no dice cómo se construye ni qué *scope* recibe. El esqueleto tiene un constructor sin parámetros
  (`internal class SingleFlight<V>`).

## Evidence

- `smart-cache-core/src/main/kotlin/io/github/edgar2701/smartcache/internal/InternalApi.kt`: `internal interface LocalCache`
  (línea 85) sin implementación; `internal class SingleFlight<V>` sin constructor declarado (línea 131).
- ACCEPTANCE-TESTS.md, filas UT-LOCALCACHE y UT-SINGLEFLIGHT: "ticker inyectado", "SupervisorJob", "ejecución inline".

## Task blocked

T-R.2a (UT-LOCALCACHE, UT-SINGLEFLIGHT). También T-2.2 y T-2.3.

## Opciones (decisión del mantenedor)

Añadir al Anexo A: el tipo de ticker inyectable, la fábrica de `LocalCache` (con su tarea dueña, T-2.2) y los parámetros
de construcción de `SingleFlight<V>` (*scope* y dispatcher), con owner T-2.3.

## Resolución (T-R.2a, 2026-12-16)

LocalCache: fila del Anexo `CaffeineLocalCache(clock: MonotonicClock, maximumEntries: Long?, maximumWeight: Long?)` con
dueña T-2.2. El ticker es `MonotonicClock`, que ya estaba en el Anexo. UT-LOCALCACHE está escrita en rojo.

SingleFlight: fila del Anexo `SingleFlight<V>(scope: CoroutineScope)` con dueña T-2.3; el `scope` aporta el `SupervisorJob`
y el dispatcher. M-2 ya admite `kotlinx-coroutines-core-jvm` (ver PLAN-DEFECT-013). UT-SINGLEFLIGHT está escrita en rojo,
salvo la cláusula de carrera perdida, pendiente en PLAN-DEFECT-013.

UT-LOCALCACHE: el efecto de `cleanUp()` no es observable con la interfaz `LocalCache` tal como está en el Anexo, porque no
expone tamaño. La prueba solo comprueba que una entrada vencida no se lee. Para probar `cleanUp()` de verdad hace falta
decidir un punto de observación (por ejemplo, un `estimatedSize()` `@InternalSmartCacheApi`) y añadirlo al Anexo.
Resuelto en PLAN-DEFECT-016: `LocalCache.estimatedSize()` es el punto de observación de `cleanUp()`, y UT-LOCALCACHE lo comprueba.

**Revisión (PR #28, hallazgo 10).** `CaffeineLocalCache` recibe `limit: L1Limit` (sellado: `Entries` o `Weight`), en lugar de
dos parámetros nulables. Ver PLAN-DEFECT-005 para `CacheConfig.l1Limit`.
