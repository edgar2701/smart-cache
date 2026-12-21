# Plan-defect: tres puntos que las recomendaciones aprobadas de PLAN-DEFECT-028, 030 y 032 no fijan (suspensión de `Hook`, `SMARTCACHE_CONFIG` ausente y entrada de `ManagerTestHooks`)

## Cited section

PLAN §11.2, Anexo A (filas `SmartCacheSettings`, `ManagerTestHooks`, `FaultyL2Store`, `FaultyBus`, `FaultRule`: `Hook(action: () -> Unit)`).
PLAN §5.2 (firma normativa `smartCacheManager(l2Store, invalidationBus, keyPrefix, configure)`). PLAN §5.5 y DM-44 (PLAN.md §14):
«`SmartCacheSettings.load()` lo lee al arrancar»; el archivo es `SMARTCACHE_CONFIG`. PLAN §9.4 (inyección mediante
`@InternalSmartCacheApi`). PLAN §0.11 (si una prueba o una implementación necesita un símbolo o un comportamiento que el plan no fija,
el ejecutor se detiene). PLAN-DEFECT-028 (opción A), PLAN-DEFECT-030 (opciones A y C), PLAN-DEFECT-032 (opciones A y C, con la
sub-decisión «requiere fijar si la acción puede suspender»).

## Defect

La aplicación de las recomendaciones aprobadas (2026-12-20) deja tres puntos sin fijar. No se han decidido; cada uno tiene un
marcador en el código o en el Anexo.

1. **Suspensión de `FaultRule.Hook` (PLAN-DEFECT-032, opción A).** La opción A exige fijar si la acción del gancho puede suspender,
   porque entregar la invalidación desde ella requiere `InvalidationBus.publish` o `manager.invalidate`, que son `suspend`. El
   Anexo A fija `Hook(action: () -> Unit)`, y el esqueleto se ha mantenido así. Sin esta decisión, INV-I1b no puede escribirse con
   su gancho de intercalado, y AT-D13 y AT-D21 (T-5.3) tampoco si el gancho debe entregar algo.

2. **`SmartCacheSettings.load()` sin `SMARTCACHE_CONFIG` (PLAN-DEFECT-028, opción A).** DM-44 dice que `load()` lee la ruta de
   `SMARTCACHE_CONFIG` al arrancar, pero no dice qué pasa si la variable no está definida, ni si la ruta que contiene no existe.
   El esqueleto deja `TODO("T-5.1")`. T-5.1 no puede implementar ese camino sin inventar la excepción y su mensaje (§0.11). La
   sobrecarga de pruebas recibe `path` y no depende de este punto; AT-CFG01 a 03 no se bloquean.

3. **Entrada de `ManagerTestHooks` (PLAN-DEFECT-030, opción A).** El archivo describe la entrada como «la fábrica
   `smartCacheManager(...)` o el builder». La aplicación la coloca en `PubSubManagerConfig.Builder.testHooks`
   (`@InternalSmartCacheApi`), porque añadir un parámetro a la fábrica cambia la firma normativa de §5.2. Esta elección es
   provisional hasta que el mantenedor la confirme.

## Task blocked

- Punto 1: INV-I1b (T-5.2b) y la parte de AT-D13 y AT-D21 (T-5.3) que use un gancho con acción suspendida.
- Punto 2: la implementación de `SmartCacheSettings.load()` sin argumentos y del camino sin `SMARTCACHE_CONFIG` (T-5.1). No bloquea
  AT-CFG01 a 03, que usan la sobrecarga con `path`.
- Punto 3: el paso de `ManagerTestHooks` por `ManagerHarness` (T-R.2c1, para AT-K05, AT-K06, AT-K07, AT-K14 e INV-I6). Si la
  decisión es la fábrica, el cambio es de firma en §5.2 y de `ManagerHarness`.

## Opciones (decisión del mantenedor)

Punto 1 (`Hook`):
A. Mantener `Hook(operation, action: () -> Unit)`. La entrega de la invalidación desde el gancho se hace con una API de prueba no
   suspendida (p. ej. la del `InMemoryBusHub`). Sin cambio de firma.
B. `Hook(operation, action: suspend () -> Unit)`. Cambia la firma del Anexo A; el gancho puede llamar a `publish` o a
   `invalidate`. El gancho se ejecuta dentro de la corrutina de la operación de L2 (PLAN-DEFECT-032).

Punto 2 (`SMARTCACHE_CONFIG`):
A. `SmartCacheSettings.load()` lanza `IllegalArgumentException` que nombra `SMARTCACHE_CONFIG` si la variable no está definida, y
   con la misma excepción, sin mostrar la ruta, si el archivo no existe.
B. Variable no definida: `IllegalArgumentException` que nombra `SMARTCACHE_CONFIG`. Archivo inexistente: `NoSuchFileException` de
   `java.nio.file` sin envolver.

Punto 3 (entrada de `ManagerTestHooks`):
A. `PubSubManagerConfig.Builder.testHooks(hooks)` (aplicada provisionalmente).
B. Parámetro `testHooks: ManagerTestHooks? = null` en `smartCacheManager(l2Store, invalidationBus, keyPrefix, configure)`. Cambia la
   firma normativa de §5.2 (con valor por defecto, sin romper llamadas existentes).

Recomendación: punto 1, A si la entrega de la invalidación puede hacerse sin suspender, y B si no; el mantenedor decide con los
datos de INV-I1b. Punto 2, A (un error único para la variable y el archivo, con el nombre de la variable como pista). Punto 3, A,
para no cambiar la firma normativa de §5.2.

## Estado

Resuelto (punto 1: opción B; punto 2: opción A; punto 3: opción A) por el mantenedor, 2026-12-20.

- **Punto 1 (`Hook`): opción B.** La recomendación era condicional: A si la invalidación desde el gancho puede entregarse sin suspender,
  y B si no. Comprobado con las firmas del Anexo A:
  - El SPI sí tiene un punto de entrega no suspendido: `BusListener.onMessage` es `fun` («sin bloquear», PLAN §5.6), y el coordinador
    recibe con `onBusMessage(bytes)`, que tampoco suspende.
  - Pero el testkit no expone ese punto a una prueba. `InMemoryBusHub.newBus()` solo entrega dentro de `InvalidationBus.publish`, que es
    `suspend`. `FaultyBus.addRule(InjectPayload)` sustituye el payload de un mensaje que ya está en tránsito; no origina una entrega. Y
    `InvalidationPublisher.enqueue` no es accesible desde el manager ni desde `internalOverrides`.
  - Hacer posible una entrega no suspendida exigiría un símbolo nuevo del Anexo A (un *handle* del suscriptor o un método del hub), es
    decir, un cambio fuera de las firmas sin cambio. Por eso se aplica B.
  - Cambios de B: `FaultRule.Hook(operation, action: suspend () -> Unit)` en PLAN §11.2 (fila `FaultyL2Store`, `FaultyBus`, `FaultRule`),
    en `TestkitApi.kt` (KDoc y firma), en `smart-cache-testkit/api/smart-cache-testkit.api` (regenerado) y en las pruebas que lo usan:
    `UtFaultyRedTest` (`FaultRule.Hook { ... }`, sin cambios de texto) e `InvI1bBetweenTicketAndPutRedTest` (nueva).
- **Punto 2 (`SMARTCACHE_CONFIG`): opción A.** `SmartCacheSettings.load()` lanza `IllegalArgumentException` que nombra `SMARTCACHE_CONFIG` si
  la variable no está definida, y la misma excepción sin mostrar la ruta si el archivo no existe. Reflejado en PLAN §11.2 (fila
  `SmartCacheSettings`) y en el KDoc de `SmartCacheSettings.load()` (`Config.kt`). La sobrecarga con `path` no cambia.
- **Punto 3 (entrada de `ManagerTestHooks`): opción A.** Sin cambios de código. La entrada es `PubSubManagerConfig.Builder.testHooks`, y
  PLAN §11.2 la marca como confirmada.
