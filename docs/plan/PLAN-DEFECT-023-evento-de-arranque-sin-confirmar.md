# Plan-defect: ¿el arranque sin confirmar emite `Degraded(STARTUP_UNCONFIRMED)`? (T-R.2b, T-4.6b)

## Cited section

PLAN §6.3, «Arranque (`start()`)»: «Si no llega [el *loopback*]: arranca con `isChannelDegraded = true` (`STARTUP_UNCONFIRMED`)»;
§6.3, `onLossDetected(reason)`: emite `Degraded(reason)`; §5.6 (`DegradedReason`); ACCEPTANCE-TESTS.md, fila AT-D08:
«arranca `Degraded(STARTUP_UNCONFIRMED)` y reintenta cada `heartbeatInterval`».

## Defect

§6.3 no dice si el arranque sin confirmar pasa por `onLossDetected` (y por tanto emite el evento `Degraded` y cuenta en
`degradedTransitions`) o si solo fija el estado. La fila AT-D08 habla de «arranca `Degraded(...)`», que puede leerse como estado
(`health`) o como evento. La prueba de AT-D08 exige las dos cosas.

## Task blocked

AT-D08 (T-R.2b y T-4.6b); también decide si `degradedTransitions` cuenta el arranque sin confirmar.

## Opciones (decisión del mantenedor)

A. **Pasa por `onLossDetected(STARTUP_UNCONFIRMED)`**: emite `Degraded(STARTUP_UNCONFIRMED)` y cuenta como transición. Es coherente
   con las demás razones y deja a los observadores ver el arranque degradado. Es lo que la prueba ya afirma.
B. **Solo fija el estado** (`health` y `isChannelDegraded`), sin evento ni transición. Menos ruido, pero el arranque degradado
   solo se ve consultando `health`; hay que quitar la aserción del evento en AT-D08.

## Recomendación

A.

## Estado

Resuelto: opción A (ver la decisión abajo).

## Decisión del mantenedor (2026-12-17)

**Opción A.** El arranque sin confirmar pasa por `onLossDetected(STARTUP_UNCONFIRMED)`: emite `Degraded(STARTUP_UNCONFIRMED)` y cuenta en
`degradedTransitions` (§6.3, línea de `onLossDetected`; §5.6). Matiz: una degradación ya activa no cuenta como transición nueva
(`onLossDetected` con `isChannelDegraded` ya activo solo actualiza el motivo), así que el reintento cada `heartbeatInterval` no vuelve a
emitir ni a contar. AT-D08 lo comprueba con un único evento `Degraded(STARTUP_UNCONFIRMED)` tras los reintentos.

## Aplicado

- Aserción adicional en AT-D08 (un solo evento tras los reintentos). Sin cambios en el stub ni en el Anexo A.

## Nota sobre el reloj (resuelto en las pruebas, sin contrato)

La revisión planteó con qué reloj se mide `startTimeout`. PLAN §9.4 ya lo fija: los relojes inyectados se derivan de
`testScheduler.timeSource`. El harness de las pruebas del coordinador usa ahora un reloj leído del scheduler (`SchedulerClock`), así
que `start()` y el reloj avanzan juntos.
