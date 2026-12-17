# Plan-defect: constructores y dependencias de la Fase 4 sin contrato (T-R.2b)

## Cited section

PLAN §6.3 (pseudocódigo del coordinador, publicador y latidos), §7.3 (mensaje de bus), §5.6 (`InvalidationBus`, `MonotonicClock`,
`WallClock`, `RandomSource`), §11.2 (Anexo A: filas `InvalidationCoordinator`, `InvalidationPublisher`, `HeartbeatEmitter`,
`InvalidationTracker`); ACCEPTANCE-TESTS.md, filas AT-D05 a AT-D10, AT-D15 a AT-D19b, AT-D22, INV-I3, INV-I4, INV-I5, INV-I10,
UT-PUBLISHER y UT-COORDINATOR.

## Defect

En `InternalApi.kt` (esqueleto de T-R.1), las clases de la Fase 4 se declaran sin parámetros:

- `InvalidationPublisher()`, `HeartbeatEmitter()`, `InvalidationCoordinator()`, `InvalidationTracker()`.

Las pruebas necesitan construirlas con dependencias: un bus (`InMemoryBusHub` o `FaultyBus`), relojes inyectables
(`MonotonicClock`, `WallClock`), `RandomSource`, una L1 simulada (`LocalCache`), y la configuración (`gapEpisodesBeforeDegrading`,
`gapWindow`, intervalo y *timeout* de latidos, `publishTimeout`, capacidades de cola). El plan no declara qué recibe cada
clase ni en qué orden. Sin esa firma no se puede escribir ninguna de las 22 pruebas restantes de T-R.2b sin inventarla.

Ya se escribieron en rojo (sin dependencias): AT-S04, AT-D11 y UT-FUZZ-WIRE, que usan `Envelope` y `WireCodec`, objetos con firma
completa.

## Task blocked

T-R.2b (22 pruebas). Dueñas: T-4.4 (UT-PUBLISHER, AT-D10, INV-I5), T-4.5 (AT-D09), T-4.6a (AT-D05, AT-D15 a AT-D19b, INV-I3,
INV-I10, UT-COORDINATOR), T-4.6b (AT-D06 a AT-D08, INV-I4, AT-D22 según fila).

## Opciones (decisión del mantenedor)

A. **Constructores con dependencias explícitas** en el Anexo A, con una fila por clase. Ejemplo de forma (no fijada):
   `InvalidationCoordinator(config: CoordinatorConfig, monotonicClock: MonotonicClock, wallClock: WallClock, l1: LocalCache,
   tracker: InvalidationTracker, bus: InvalidationBus)`, con `CoordinatorConfig` como tipo nuevo en el Anexo. Las pruebas pasan dobles.
B. **Fábrica interna de prueba** (`internal fun` en el módulo de tests) que construye el grafo completo a partir de un único
   `Harness`. El Anexo solo fija la firma de la fábrica. Menos filas, pero el grafo queda oculto a las tareas que lo implementan.
C. **Usar `smartCacheManager` como fixture** en lugar de las clases internas. No es viable: el manager es T-5.1, que depende de
   T-4.6b, así que las pruebas de T-4.6a no podrían compilar ni ejecutarse en su tarea.

## Recomendación

A. Las firmas explícitas coinciden con el estilo del Anexo (`SingleFlight(scope)` en T-R.1) y dejan a cada tarea dueña saber
qué implementar. B oculta el contrato a quien implementa. C queda descartada por la cadena de dependencias.

## Estado

Pendiente de decisión. Las pruebas de T-R.2b restantes no se escriben hasta fijar la firma.
