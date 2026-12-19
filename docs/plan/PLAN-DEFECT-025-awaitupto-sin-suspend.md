# Plan-defect: `PublishTicket.awaitUpTo` no es `suspend` (T-R.2b, T-4.4)

## Cited section

PLAN §9.4 (tiempo virtual: `runTest`, `TestScope.testScheduler`; sin tiempo real) y §9.5 (prohibido `Thread.sleep` en pruebas de
concurrencia). §11.2 Anexo A, fila `InvalidationPublisher` (`PublishTicket.awaitUpTo(timeout): PublishResult`). §6.3, pseudocódigo de
`put` e `invalidateAll` (líneas que llaman a `awaitUpTo(publishTimeout)`), que ya viven en funciones `suspend`. PLAN-DEFECT-017 y
PLAN-DEFECT-020 (firmas aprobadas del publicador).

## Defect

El Anexo A declara `awaitUpTo` sin `suspend`. Una prueba que espera la confirmación no puede suspender, así que tiene que bloquear el
hilo: `Thread.sleep` y un tope en tiempo real (`waitUntil`), con un scope sobre `Dispatchers.Default`. Eso contradice §9.4 y §9.5 y
hace que las pruebas dependan del reloj de pared.

## Task blocked

UT-PUBLISHER y AT-D10 (T-R.2b; dueñas de T-4.4). INV-I5 también llama a `awaitUpTo`, pero ya está dentro de `runBlocking`, así que la
firma `suspend` compila sin cambios en esa prueba.

## Opciones

A. **`suspend fun awaitUpTo(timeout: Duration): PublishResult`** (la aplicada): las pruebas corren en `runTest` con tiempo virtual.
B. Descartada: mantener la firma sin `suspend` obliga a bloquear dentro de `runTest` (o a usar tiempo real), incompatible con §9.4 y §9.5.

## Estado

Resuelto y aplicado: opción A, confirmada por el mantenedor el 2026-12-17 («Confirmo las opciones recomendadas»).

## Decisión (confirmada por el mantenedor, 2026-12-17)

`PublishTicket.awaitUpTo` es `suspend fun awaitUpTo(timeout: Duration): PublishResult`. Las pruebas que la usan corren en `runTest`
con tiempo virtual (`advanceTimeBy`, `runCurrent`, `advanceUntilIdle`) y un `CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))`
que se cancela en `finally`. El reloj es `SchedulerClock`, como en el harness del coordinador. El mantenedor confirmó la opción A.

## Aplicado

- Anexo A (§11.2 de `PLAN.md`): firma `suspend` y mención de este defecto.
- `InternalApi.kt`: `suspend fun awaitUpTo(...) = TODO("T-4.4")`.
- `UtPublisherRedTest.kt` y `AtD10QueueOverflowRedTest.kt`: `runTest` con tiempo virtual; sin `Thread.sleep`, `Dispatchers.Default`
  ni `waitUntil`. La primera llamada sigue siendo el `TODO("T-4.4")` del publicador.
- `PublisherFixtures.kt`: se elimina `waitUntil` (tiempo real con `Thread.sleep`), que solo usaban esas dos pruebas.
