# Plan-defect: constructores y dependencias de la Fase 4 sin contrato (T-R.2b)

## Cited section

PLAN §6.3 (pseudocódigo del coordinador, publicador y latidos), §7.3 (mensaje de bus), §11.2 Anexo A (`MonotonicClock`,
`WallClock`, `RandomSource`, `InMemoryL2Store(clock: WallClock)` en la línea 1281, `FaultyBus(delegate: InvalidationBus)` en la
línea 1283), §11.3 Anexo B (variables del pseudocódigo: `localCache` línea 1326, `tracker` línea 1327); ACCEPTANCE-TESTS.md, filas
AT-D05 a AT-D10, AT-D15 a AT-D19b, AT-D22, INV-I3, INV-I4, INV-I5, INV-I10, UT-PUBLISHER y UT-COORDINATOR.

## Defect

En `InternalApi.kt` (esqueleto de T-R.1), estas clases de la Fase 4 se declaran sin parámetros en su constructor:

- `InvalidationPublisher()`, `HeartbeatEmitter()`, `InvalidationCoordinator()`.

El Anexo A (§11.2) da solo los métodos de estas clases, sin firma de constructor. El Anexo B (§11.3) describe sus variables del
pseudocódigo (por ejemplo, una `localCache` por caché registrada), pero no qué dependencias recibe cada clase al construirse. Las pruebas necesitan un bus (`InMemoryBusHub` o `FaultyBus`), relojes inyectables
(`MonotonicClock`, `WallClock`), `RandomSource`, una L1 simulada (`LocalCache`) y la configuración (`gapEpisodesBeforeDegrading`,
`gapWindow`, intervalo y *timeout* de latidos, `publishTimeout`, capacidades de cola). Sin esa firma no se puede escribir ninguna
de las 19 pruebas que dependen de estas clases sin inventarla.

`InvalidationTracker` no está afectado: el Anexo B lo declara «uno por manager», y el pseudocódigo (PLAN.md:573-577) inicializa
sus contadores dentro de la clase, sin dependencias inyectadas. Sus pruebas
(UT-TRACKER) se escribieron en rojo con su constructor sin parámetros.

Ya se escribieron en rojo: AT-S04, AT-D11, UT-FUZZ-WIRE y UT-TRACKER. Estas usan `Envelope`, `WireCodec` e `InvalidationTracker`, sin
dependencias pendientes.

## Task blocked

19 pruebas de T-R.2b. Dueñas: T-4.4 (UT-PUBLISHER, AT-D10, INV-I5), T-4.5 (AT-D09), T-4.6a (AT-D05, AT-D15, AT-D16, AT-D17,
AT-D18, AT-D19, AT-D19b, AT-D22, INV-I3, INV-I10, UT-COORDINATOR), T-4.6b (AT-D06, AT-D07, AT-D08, INV-I4).
> Superado por PLAN-DEFECT-024: AT-D17, AT-D22, INV-I10 y UT-COORDINATOR pasan a T-4.6b. La lista anterior es histórica.

Las dos pruebas restantes de la fila (UT-ENVELOPE y UT-FUZZ-ENVELOPE) están bloqueadas por PLAN-DEFECT-018, no por este.

## Opciones (decisión del mantenedor)

A. **Constructores con dependencias explícitas** en el Anexo A, con una fila por clase. Forma de ejemplo, no fijada:
   `InvalidationCoordinator(config: CoordinatorConfig, monotonicClock: MonotonicClock, wallClock: WallClock, l1: LocalCache,
   tracker: InvalidationTracker, bus: InvalidationBus)`, con `CoordinatorConfig` como tipo nuevo en el Anexo. Las pruebas pasan dobles.
B. **Fábrica interna de prueba** (`internal fun` en el módulo de tests) que construye el grafo completo a partir de un único
   `Harness`. El Anexo solo fija la firma de la fábrica. Menos filas, pero el grafo queda oculto a las tareas que lo implementan.
C. **Usar `smartCacheManager` como fixture** en lugar de las clases internas. No es viable: el manager es T-5.1, que depende de
   T-4.6b, así que las pruebas de T-4.6a no podrían compilar ni ejecutarse en su tarea.

## Recomendación

A. El Anexo ya fija firmas con dependencias explícitas para otras clases del mismo tipo, como `InMemoryL2Store(clock: WallClock)` y
`FaultyBus(delegate: InvalidationBus)`. Dar la misma forma a las clases de la Fase 4 deja a cada tarea dueña saber qué implementar.
B oculta el contrato a quien implementa. C queda descartada por la cadena de dependencias.

## Resolución de la decisión (T-R.2b, 2026-12-17)

**Decisión del mantenedor: opción A**, constructores con dependencias explícitas.

**Estado: resuelto y aplicado.** Las firmas están en la §11.2 Anexo A (una fila por clase) y en `InternalApi.kt`. La forma final es
la propuesta de abajo más las extensiones de PLAN-DEFECT-020 (`eventSink`, `enqueueHeartbeat()`, `overflowCount()`, `health`),
PLAN-DEFECT-021 (`publisher` en el coordinador) y PLAN-DEFECT-022 (`startTimeout`, `logger` y estado de salud).

Las pruebas de T-R.2b que dependen de estas clases están escritas en rojo.

## Propuesta de firmas (aplicada)

Firmas de mínimo contrato, aplicadas. Los valores por defecto salen de `SmartCacheDefaults` (PLAN §8), así que no se añaden tipos de
configuración nuevos. Esta propuesta es histórica: no recoge los parámetros añadidos después (ver la sección anterior).

```
InvalidationPublisher(
    scope: CoroutineScope,                       // para el emisor único (como SingleFlight(scope))
    bus: InvalidationBus,
    originId: UUID,                              // UUID aleatorio por manager (§7.3)
    wallClock: WallClock,
    monotonicClock: MonotonicClock,
    queueCapacity: Int = PUBLISH_QUEUE_CAPACITY,
    publishTimeout: Duration = DEFAULT_PUBLISH_TIMEOUT,
)

HeartbeatEmitter(
    scope: CoroutineScope,
    publisher: InvalidationPublisher,
    randomSource: RandomSource,
    heartbeatInterval: Duration = DEFAULT_HEARTBEAT_INTERVAL,
)

InvalidationCoordinator(
    scope: CoroutineScope,
    originId: UUID,                              // propio origen: para FORGED_OWN_ORIGIN (D-37)
    bus: InvalidationBus,
    wallClock: WallClock,
    monotonicClock: MonotonicClock,
    tracker: InvalidationTracker,
    localCaches: Map<String, LocalCache>,        // una L1 simulada por caché
    gapEpisodesBeforeDegrading: Int = DEFAULT_GAP_EPISODES_BEFORE_DEGRADING,
    gapWindow: Duration = DEFAULT_GAP_WINDOW,
    heartbeatInterval: Duration = DEFAULT_HEARTBEAT_INTERVAL,
    heartbeatTimeout: Duration = DEFAULT_HEARTBEAT_TIMEOUT,
    failOnBusUnavailable: Boolean = false,
)
```

Dobles de prueba que hacen falta además de los existentes (`InMemoryBusHub`, `FaultyBus`, `SeededRandomSource`):

- Un reloj virtual que implemente `MonotonicClock` y `WallClock` a la vez, con `advance(duration)`. Aplicado como `VirtualClock` en
  `smart-cache-core` (testFixtures, §11.2 Anexo A), no en `smart-cache-testkit` como decía la propuesta. El harness del coordinador
  usa en su lugar `SchedulerClock`, derivado de `testScheduler` (PLAN §9.4; PLAN-DEFECT-023).
- `scope` de prueba: `TestScope` de `kotlinx-coroutines-test`, con el tiempo virtual de la corrutina enlazado al reloj virtual.
  Está aprobado por DM-2 y D-25 (PLAN.md:92 y :209); no es una decisión abierta.

Preguntas abiertas de la propuesta, resueltas al aplicarla:

1. `scope` es parámetro de constructor en las tres clases (Anexo A).
2. `failOnBusUnavailable` es parámetro de constructor de `InvalidationCoordinator` (Anexo A); AT-D08 lo pasa así en
   `CoordinatorHealthRedTest`.
