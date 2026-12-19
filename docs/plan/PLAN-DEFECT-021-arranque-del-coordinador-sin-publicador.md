# Plan-defect: arranque del coordinador sin publicador de latidos (T-R.2b, T-4.6a)

## Cited section

PLAN §6.3, «Arranque (`start()`)»: suscribir (`bus.start`), emitir un *heartbeat*, esperar su *loopback* hasta `startTimeout`; si no
llega, arranca con `STARTUP_UNCONFIRMED` y reintenta cada `heartbeatInterval`; con `failOnBusUnavailable = true` lanza
`L2UnavailableException`. §11.2 Anexo A (`InvalidationCoordinator`, `InvalidationPublisher`, `HeartbeatEmitter`); PLAN-DEFECT-017
(firmas aprobadas); ACCEPTANCE-TESTS.md, filas AT-D08 y las de salud del coordinador (AT-D06, AT-D07, INV-I4).

## Defect

El coordinador debe emitir un latido al arrancar, pero su constructor aprobado (PLAN-DEFECT-017, PLAN-DEFECT-020) no recibe ningún
publicador ni emisor. Sin él, `start()` no puede emitir el latido ni esperar su *loopback*, y AT-D06, AT-D07, AT-D08 y las
pruebas de salud no pueden arrancar en `Healthy`.

## Task blocked

Las 15 pruebas restantes de T-R.2b que dependen de `start()` (AT-D05, AT-D06, AT-D07, AT-D08, AT-D15 a AT-D19b, AT-D22, INV-I3,
INV-I4, INV-I10, UT-COORDINATOR).

## Opciones (decisión del mantenedor)

A. **El coordinador recibe el publicador** (`publisher: InvalidationPublisher`) y en `start()` encola un latido con
   `publisher.enqueueHeartbeat()`. Es el mismo publicador que usa el `HeartbeatEmitter`, así que comparte cola y `sequence`.
B. **El coordinador recibe una función** `startupHeartbeat: () -> Unit` que el manager (T-5.1) cablea con el publicador. Oculta la
   dependencia, pero el test no puede verificar que se haya emitido un latido propio.
C. **El arranque lo hace el manager** (T-5.1). El coordinador no emite nada en `start()` y la prueba de arranque se escribe contra el
   manager. Esto cambia el dueño de AT-D08 y no es viable con las pruebas de T-4.6b.

## Recomendación

A. Sigue §6.3 tal cual (el coordinador emite su latido) y es la única opción que deja las pruebas de arranque en la tarea dueña.
B oculta la dependencia que A hace explícita. C descarta las pruebas de salud en T-4.6b.

## Estado

Resuelto: opción A (ver la decisión abajo).

## Decisión del mantenedor (2026-12-17)

**Opción A.** El constructor de `InvalidationCoordinator` añade `publisher: InvalidationPublisher`, y `start()` encola un latido con `publisher.enqueueHeartbeat()`. Aplicado en `InternalApi.kt` y en la fila del Anexo A.
