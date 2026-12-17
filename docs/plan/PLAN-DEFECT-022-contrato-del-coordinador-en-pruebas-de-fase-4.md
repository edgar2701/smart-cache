# Plan-defect: contrato del coordinador que las pruebas de Fase 4 necesitan (T-R.2b)

## Cited section

PLAN §6.3 («Arranque (`start()`)», «Coordinador (un único actor)», `onMessage`, `onGapDetected`, `onLossDetected`; `isChannelDegraded`
y `degradedReason` «para los lectores»), §6.6 (`DEFAULT_START_TIMEOUT` = 10 s), §8.1 (log de auditoría de `INVALIDATE_ALL`), §11.2
Anexo A (`InvalidationCoordinator`); PLAN-DEFECT-017, 020 y 021; ACCEPTANCE-TESTS.md, filas AT-D06, AT-D07, AT-D08, AT-D16, AT-D17,
INV-I4 y UT-COORDINATOR.

## Defect

Cuatro huecos que impiden escribir las pruebas restantes del coordinador sin inventar contrato:

1. **`start()` y `startTimeout`.** §6.3 dice que `start()` espera el *loopback* del latido hasta `startTimeout`. El stub es una
   función no suspendible y el constructor no tiene `startTimeout`. En tiempo virtual una espera bloqueante no avanza.
2. **Contadores.** AT-D16 y AT-D17 afirman `gapEpisodes` y `messagesIgnoredByReason`. No hay ningún contador interno ni forma de
   leerlo desde el coordinador.
3. **Log de auditoría.** UT-COORDINATOR exige el log INFO al recibir `INVALIDATE_ALL`. El constructor no recibe `SmartCacheLogger`.
4. **Estado del canal.** §6.3 define `isChannelDegraded` y `degradedReason` como lectura para otros componentes. El stub solo
   expone `health`, que es de T-4.6b; INV-I4 y AT-D05 necesitan leer el estado desde T-4.6a.

## Task blocked

AT-D05, AT-D06, AT-D07, AT-D08, AT-D16, AT-D17, INV-I4 y UT-COORDINATOR de T-R.2b.

## Decisión del mantenedor (2026-12-17)

1. `suspend fun start()` y parámetro `startTimeout: Duration = DEFAULT_START_TIMEOUT` (10 s).
2. `val stats: CoordinatorStats` con `sequenceGaps`, `gapEpisodes`, `silenceDetections`, `degradedTransitions`, `messagesIgnored`
   y `messagesIgnoredByReason`; subconjunto de `ManagerStats` que el manager (T-5.1) copiará.
3. Parámetro `logger: SmartCacheLogger = SmartCacheLogger.NOOP`.
4. `isChannelDegraded: Boolean` y `degradedReason: DegradedReason?` como lectura.

## Aplicado

- `InternalApi.kt` (firma y stubs con tarea dueña T-4.6a), `SmartCacheDefaults.DEFAULT_START_TIMEOUT`, ABI y Anexo A (PLAN.md).
- AT-D15 ya llama a `start()` dentro de `runTest`, que es un contexto suspendible; no requiere cambios.
