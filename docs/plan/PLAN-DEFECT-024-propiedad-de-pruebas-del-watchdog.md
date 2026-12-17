# Plan-defect: ¿a qué tarea pertenecen las pruebas que dependen del watchdog y de la salud? (T-R.2b, T-4.6a, T-4.6b)

## Cited section

PLAN §6.3, «Coordinador (un único actor)» (purga de `knownOrigins` «en cada tick del watchdog»; `watchdog` y `onLossDetected(SILENCE)`)
y «Arranque (`start()`)»; §11, filas T-4.6a y T-4.6b (columna `Pruebas`); §11.2 Anexo A (`InvalidationCoordinator`); ACCEPTANCE-TESTS.md,
filas AT-D17, AT-D22, INV-I10 y UT-COORDINATOR.

## Defect

La fila T-4.6a asigna a su columna `Pruebas` AT-D17, AT-D22, INV-I10 y UT-COORDINATOR. Esas pruebas necesitan el *watchdog* (la purga
de orígenes ocurre en cada tick del watchdog; la detección de silencio) o la lectura de salud (`health`, `isChannelDegraded`), que son
de T-4.6b. T-4.6b depende de T-4.6a, así que T-4.6a no puede dejarlas en verde por sí sola.

**Causa.** §11 reparte la máquina de estados del coordinador por fases (huecos en T-4.6a, salud en T-4.6b), pero la purga de orígenes
se programa en el tick del watchdog (§6.3), que es de T-4.6b. Las pruebas de T-4.6a comprueban efectos que solo T-4.6b puede producir.

**Comprobado en el código de pruebas (2026-12-17):**

- **AT-D17** (`CoordinatorChecksRedTest.kt`): la parte de duplicados (`MessageIgnored(DUPLICATE)`, contador, L1 intacta) no necesita el
  watchdog, pero la aserción final (A purgado a 77 s, «la purga ocurre en un tick del watchdog») sí. Es un único método con un único
  `@Tag`, así que se mueve entero.
- **AT-D22** (`CoordinatorChecksRedTest.kt`): afirma `isChannelDegraded` (silencio desde 15 s) y la purga por inactividad en el tick
  del watchdog. Depende.
- **INV-I10** (`CoordinatorChecksRedTest.kt`): afirma `health` = `Degraded(SILENCE)` tras `heartbeatTimeout` + `WATCHDOG_PERIOD`. Depende.
- **UT-COORDINATOR** (`UtCoordinatorRedTest.kt`): de sus siete bloques, dependen del watchdog o de la salud dos:
  `inactiveOriginsArePurged` (purga en el tick del watchdog) y `queueOverflowDegradesWithCoordinatorOverflow` (`Degraded(COORDINATOR_OVERFLOW)`
  y `health`). Los otros cinco no dependen. El ID tiene un único `@Tag` (regla 6 de `check-traceability.sh`), así que no puede repartirse
  entre dos filas sin dividir el ID.

## Task blocked

T-4.6a (no puede cerrar su DoD con AT-D17, AT-D22, INV-I10 y UT-COORDINATOR en rojo) y T-4.6b (hereda las cuatro pruebas).

## Opciones (decisión del mantenedor)

A. **Mover la propiedad a T-4.6b.** AT-D17, AT-D22, INV-I10 y UT-COORDINATOR pasan de la columna `Pruebas` de T-4.6a a la de T-4.6b.
   Las pruebas siguen en rojo en T-R.2b. Coste: UT-COORDINATOR sale entera de T-4.6a, incluidos los cinco bloques que no dependen de
   la salud, que solo se verán en verde en T-4.6b.
B. **Dividir el ID UT-COORDINATOR** en dos IDs (por ejemplo UT-COORDINATOR y UT-COORDINATOR-HEALTH), cada uno con su `@Tag` y su fila
   en ACCEPTANCE-TESTS.md, para que T-4.6a conserve los cinco bloques. Cambia el contrato de pruebas y la regla 6; no se aplica aquí.

## Recomendación

A: no cambia ninguna prueba, ningún `@Tag` ni ninguna firma, y T-4.6b ya depende de T-4.6a.

## Estado

Resuelto y aplicado: opción A, confirmada por el mantenedor el 2026-12-17 («Confirmo las opciones recomendadas»). Quedan abiertas las dos
consecuencias de abajo (cobertura de T-4.6a y esfuerzo sin reestimar), que no cambian la decisión.

## Opción aplicada (2026-12-17, confirmada por el mantenedor)

**Opción A**, aplicada a partir de la indicación recibida. AT-D17, AT-D22, INV-I10 y UT-COORDINATOR pasan a la columna `Pruebas` de T-4.6b en PLAN §11 y a la dueña de
ACCEPTANCE-TESTS.md. Las pruebas RED siguen en T-R.2b; el código de pruebas no cambia.

## Consecuencias no declaradas (detectadas en la revisión)

- UT-COORDINATOR es la única prueba de la tarea de ALL_CACHES, del log de auditoría de `INVALIDATE_ALL` y de `MAX_KNOWN_ORIGINS`
  (comprobado en ACCEPTANCE-TESTS.md y en `smart-cache-core/src/test`). Esas funciones están en la descripción de T-4.6a (PLAN §11).
  Por tanto T-4.6a cierra sin prueba propia de ellas, y solo se verán en verde en T-4.6b.
- El esfuerzo no se ha reestimado: T-4.6a sigue en L y T-4.6b en M con 8 IDs (AT-D06, AT-D07, AT-D08, AT-D17, AT-D22, INV-I4, INV-I10,
  UT-COORDINATOR). La reestimación es del mantenedor (punto de control de calendario de PLAN §11).

## Aplicado

- PLAN §11: T-4.6a sin AT-D17, AT-D22, INV-I10 y UT-COORDINATOR; T-4.6b con las cuatro.
- ACCEPTANCE-TESTS.md: columna Dueña de AT-D17, AT-D22, INV-I10 y UT-COORDINATOR = T-4.6b.
- TRACEABILITY.md: tablas por tarea (T-4.6a, T-4.6b) y fila de INV-I10.
- Pendiente de ajuste fuera de este registro: los comentarios de cabecera de `CoordinatorChecksRedTest.kt` y `UtCoordinatorRedTest.kt`
  siguen citando T-4.6a como dueña.
