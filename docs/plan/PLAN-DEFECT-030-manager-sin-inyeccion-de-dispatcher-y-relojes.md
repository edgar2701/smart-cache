# Plan-defect: el manager no tiene punto de inyección de *dispatcher* ni de relojes para pruebas (AT-K05, AT-K06, AT-K07, AT-K14, INV-I6)

## Cited section

PLAN §9.4 («El *dispatcher* del *scope* de la caché y del manager también se inyecta: en pruebas es el `StandardTestDispatcher` de
`runTest`»; «El código de producción recibe `wallClock`, `monotonicClock` y un `CoroutineScope`/dispatcher inyectables mediante
`@InternalSmartCacheApi`»). PLAN §6.3 (`cacheScope.async(start = LAZY)`; `wallClock` para `expiresAt`; `monotonicClock` para L1).
PLAN §5.2 (firma `smartCacheManager(l2Store, invalidationBus, keyPrefix, configure)`). PLAN §5.6 (setters de
`PubSubManagerConfig.Builder`). PLAN §11.2, Anexo A (`internalOverrides`: `clearLocalCaches`, `setPublishQueueCapacity`,
`setSchemaSyncQueueCapacity`, `l1Contains`, `l1Size`, `inFlightLoadCount`, `publishOverflowCount`). PLAN §11.3, Anexo B (`cacheScope`:
«`dispatcher` = `Dispatchers.Default` salvo inyección»; `randomSource`, `wallClock`, `monotonicClock`: «inyectados (§9.4)»).
ACCEPTANCE-TESTS.md, filas AT-K05, AT-K06, AT-K07, AT-K14 e INV-I6. PLAN-DEFECT-028 (punto 1: el patrón de inyección que ya usa
el proyecto para el tiempo y el aleatorio) y PLAN-DEFECT-013 (`SingleFlight`, dispatcher inline).

## Defect

El Anexo A no define ningún punto por el que una prueba de manager (`smartCacheManager(...)` más `manager.cache(...)`) pueda:

1. fijar el *dispatcher* del *scope* de la caché (`cacheScope`), que §9.4 exige que sea el `StandardTestDispatcher` de `runTest`;
2. fijar `wallClock` y `monotonicClock` del manager (para `expiresAt` de los sobres y para el TTL de L1, §6.3 y §6.5).

`ManagerHarness` (testFixtures) pasa `VirtualClock` solo al `InMemoryL2Store`, no al manager; `internalOverrides` tampoco expone
reloj ni *dispatcher*. Sin esos puntos, el manager carga en `Dispatchers.Default` y mide el tiempo con el reloj del sistema, así que:

- **AT-K05** (`loadTimeout` de 2 s con fuente que no termina) necesita avanzar 2 s **virtuales** para que `withTimeout` de la
  carga venza. Con `Dispatchers.Default` solo es posible con espera real, que §9.4 prohíbe.
- **AT-K06** (demora virtual de la fuente y otra corrutina que se une a mitad de la carga) necesita controlar el instante en
  que se une cada llamador. Sin el *dispatcher* de prueba, el orden de unión no es determinista.
- **AT-K07** (cancelar al primer llamador antes de que termine la fuente y comprobar que el segundo recibe el valor de la carga
  compartida) necesita saber que el segundo llamador ya está unido a la carga antes de cancelar. Sin el *dispatcher* de prueba, la
  prueba no puede garantizar la precondición «dos llamadores comparten la carga».
- **AT-K14** (`l1Ttl` = 10 s, avanzar 3 s y comprobar que L1 deja de servir antes que L2) necesita que el TTL de L1 y la expiración del
  sobre (`expiresAt`) se calculen con un reloj que la prueba controle. Ninguno de los dos está expuesto.
- **INV-I6** («inspeccionar el scope de la caché»: la carga sigue activa y el *scope* no se canceló) necesita un punto de observación
  del `cacheScope` que el Anexo no define. Además, comprobar «dos llamadores comparten la carga» tiene el mismo problema de
  sincronización que AT-K07.

Las pruebas de manager que no dependen de tiempo ni de orden (AT-K03, AT-K08, AT-K12 y AT-K20 en este grupo, y AT-K15, AT-K17, AT-K18,
AT-C02, AT-C03 e INV-I7 de otros grupos) se escriben con la carga en `Dispatchers.Default`. Su resultado no depende del planificador,
pero incumplen §9.4 («en pruebas es el `StandardTestDispatcher`») hasta que se resuelva este defecto. Si la decisión lo exige, habrá
que adaptarlas al cambiar el punto de inyección; la lógica de la prueba no cambia.

## Task blocked

T-R.2c1 (grupo C1): AT-K05, AT-K06, AT-K07, AT-K14 e INV-I6 quedan **sin escribir**. Afecta también a T-5.2b (las pruebas de carga
que la tarea implementa necesitan el mismo punto para cumplir §9.4) y a T-5.1 y T-5.2a para las pruebas de manager ya escritas.

## Opciones (decisión del mantenedor)

A. **Punto de inyección `@InternalSmartCacheApi` en el manager.** Un parámetro o un setter interno con el *dispatcher* del
   *scope* de la caché, `WallClock`, `MonotonicClock` y `RandomSource`, por ejemplo una clase `ManagerTestHooks(dispatcher:
   CoroutineDispatcher, wallClock: WallClock, monotonicClock: MonotonicClock, randomSource: RandomSource)` que se pasa a la fábrica
   `smartCacheManager(...)` o al `PubSubManagerConfig.Builder`. Lo usa `ManagerHarness`, que pasa `VirtualClock` y el
   `StandardTestDispatcher` de `runTest`. Es el patrón de §9.4 y de PLAN-DEFECT-028 (opción A). Con esta opción, INV-I6 necesita
   además una sonda, ver C.
B. **Solo *dispatcher* y reloj, sin `RandomSource`.** Mismo esquema, pero sin el aleatorio. Basta para AT-K05, K06, K07 y K14
   (el jitter se fija a 0 en esas pruebas), y deja el aleatorio para T-5.2b. Es más pequeño, pero exige otra decisión para el jitter.
C. **Sonda del `cacheScope` para INV-I6.** Añadir a `internalOverrides` una sonda como `cacheScopeActive(cacheName): Boolean` (o
   `inFlightLoadActive(key): Boolean`) que devuelva si el *scope* de la caché y la carga siguen activos. Sin ella, INV-I6 solo se
   puede observar a través del árbol de corrutinas (`Job` del *loader* y de sus padres). Esa observación depende de la forma interna
   del árbol (`withTimeout` y `async`), que no es normativa, así que no se recomienda.
D. **Aceptar `Dispatchers.Default` y espera real en estas cinco pruebas.** Descartada: §9.4 prohíbe esperas en tiempo real y
   hilos reales en las pruebas de core salvo IT-12 e INV-I5.

Recomendación: A (con la sonda de C para INV-I6). Es la misma solución que el proyecto ya aplicó al tiempo y al aleatorio en
las pruebas de los componentes internos, y evita el árbol de corrutinas como interfaz de prueba.

## Estado

Resuelto (opciones A y C) por el mantenedor, 2026-12-20.

Aplicado:
- A: `ManagerTestHooks(dispatcher: CoroutineDispatcher, wallClock: WallClock, monotonicClock: MonotonicClock, randomSource:
  RandomSource)`, `@InternalSmartCacheApi`, en `smart-cache-core/src/main/kotlin/io/github/edgar2701/smartcache/internal/InternalApi.kt`.
  Entrada: `PubSubManagerConfig.Builder.testHooks(hooks: ManagerTestHooks)` (`@InternalSmartCacheApi`, `TODO("T-5.1")`) en
  `.../api/Config.kt`. El archivo dejaba elegir entre la fábrica `smartCacheManager(...)` y el builder. Se eligió el builder para no
  cambiar la firma normativa de §5.2. Confirmada: PLAN-DEFECT-033 punto 3, opción A.
- C: sonda `internalOverrides.cacheScopeActive(cacheName: String): Boolean` (`TODO("T-2.1")`). Con `inFlightLoadCount()`, que ya
  existe, cubre INV-I6: el *scope* sigue activo y la carga sigue en vuelo.
- Anexo A (PLAN.md §11.2): filas `ManagerTestHooks` e `internalOverrides` (`cacheScopeActive`).

Escritas en el PR #31 (T-R.2c1, en rojo): AT-K05, AT-K06, AT-K07, AT-K14 e INV-I6. `ManagerHarness` ya pasa `ManagerTestHooks`
(`testHooks(...)` en `newManager`).
