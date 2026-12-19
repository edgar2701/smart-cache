# Plan-defect: observabilidad, latidos en la cola y clave grande en el publicador (T-R.2b)

## Cited section

PLAN §6.3 (`InvalidationPublisher`: cola y `sequence` compartidas; `HeartbeatEmitter`: «encola un HEARTBEAT»; `onMessage`,
`onGapDetected` y `onLossDetected` emiten eventos; `invalidateAll`), §5.6 (`ManagerHealth`), §11.2 Anexo A (`CacheEventSink`,
`InvalidationPublisher`, `InvalidationCoordinator`), PLAN-DEFECT-017 (firmas de Fase 4); ACCEPTANCE-TESTS.md, filas UT-PUBLISHER,
AT-D10, AT-D09, INV-I5 y las pruebas del coordinador.

## Defect

Tres huecos que impiden escribir las pruebas de Fase 4 sin inventar contrato:

1. **Observabilidad.** Las pruebas del coordinador afirman eventos (`SequenceGapDetected`, `MessageIgnored(reason)`,
   `Degraded(reason)`, `Recovered`) y el estado de salud. El esqueleto no da ningún canal para eventos al coordinador ni al
   publicador, y el coordinador no expone su estado. AT-D10 pide además `invalidationPublishOverflows`, que solo existe como
   estadística del manager.
2. **Latidos en la cola.** §6.3 dice que el emisor de latidos «encola un HEARTBEAT» con la `sequence` compartida con las
   invalidaciones (INV-I5). La API del publicador solo tiene `enqueue` y `enqueueAll`, así que no hay forma de encolar un latido.
3. **Clave grande en el publicador.** UT-PUBLISHER pide «clave > MAX_KEY_BYTES», pero el plan solo fija el rechazo en `put` y
   `get` (§6.3, `IllegalArgumentException`).

## Task blocked

UT-PUBLISHER, AT-D10 y AT-D09 (T-4.4, T-4.5); el resto de pruebas del coordinador (T-4.6a, T-4.6b).

## Decisión del mantenedor (2026-12-17)

**Opción A en los tres puntos.**

1. El publicador y el coordinador reciben `eventSink: CacheEventSink = CacheEventSink { }` (interfaz interna ya existente, con
   no-op por defecto). El coordinador expone `health: ManagerHealth` como lectura. El publicador expone `overflowCount(): Long`.
2. El publicador añade `enqueueHeartbeat(): PublishTicket`, con la misma cola y la misma `sequence` que las invalidaciones.
3. Una clave mayor que `MAX_KEY_BYTES` lanza `IllegalArgumentException` en `enqueue`, igual que `put` y `get`. No se publica nada.

## Estado

Resuelto y aplicado (T-R.2b, 2026-12-17). La semántica de `overflowCount()` quedó decidida el 2026-12-19 (ver «Decisión»). No queda nada pendiente de esta propuesta.

## Aplicado

- `InternalApi.kt`: parámetros `eventSink` en `InvalidationPublisher` e `InvalidationCoordinator`; `enqueueHeartbeat()`,
  `overflowCount()` y `health` como stubs con su tarea dueña (T-4.4 y T-4.6b); validación de `MAX_KEY_BYTES` en `enqueue`
  documentada en el stub.
- PLAN.md, §11.2 Anexo A (filas `InvalidationPublisher` e `InvalidationCoordinator`).
- `smart-cache-core/build.gradle.kts`: `testImplementation(project(":smart-cache-testkit"))`, para `InMemoryBusHub` en las pruebas
  de core (decisión del mantenedor: core test depende de testkit). Ninguna prueba de core usa `FaultyBus`; lo usa
  `UtFaultyRedTest.kt` en testkit (helper en la línea 46, llamadas en las líneas 87–135).
- Pruebas escritas en rojo que dependen de estas firmas: UT-PUBLISHER, AT-D09, AT-D10 e INV-I5 (publicador) y las del coordinador,
  que usan `eventSink`, `publisher` y `health`.

## Decisión: semántica de `overflowCount()`

El mantenedor decidió el 2026-12-19 la **Lectura A, por episodio**: `overflowCount()` cuenta episodios de desbordamiento
(un vaciado de la cola por desbordamiento = +1), con independencia de cuántas solicitudes se descarten en ese episodio.
Se descarta la Lectura B (contar cada solicitud rechazada por cola llena).

- **Lo que fija AT-D10** (`AtD10QueueOverflowRedTest.kt`): una ráfaga de `TEST_OPERATION_COUNT` = 10.000 solicitudes con
  `queueCapacity = 2` y el bus bloqueado, y tras liberarlo exige `overflowCount() == 1` y exactamente dos `INVALIDATE_ALL`
  (uno de `"a"` y otro de `"b"`). Con la Lectura A, el valor 1 es el esperado. La aserción de AT-D10 no cambia.
- **Qué se aplicó (solo texto):** el KDoc de `overflowCount()` en `InternalApi.kt`, la fila `InvalidationPublisher` del Anexo A
  y el párrafo de `InvalidationPublisher` en §6.3 de `PLAN.md` dicen que cada desbordamiento es un episodio y suma 1 a
  `invalidationPublishOverflows`. Ningún código ejecutable ni prueba cambia.
