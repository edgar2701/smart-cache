# Plan-defect: INV-I5 y UT-COORDINATOR usan hilos reales, contra PLAN §9.4 (T-R.2b, T-4.4, T-4.6b)

## Cited section

PLAN §9.4 («ningún componente usa hilos reales salvo IT-12, que es la única prueba multi-hilo (`Dispatchers.Default`) y no usa tiempo
virtual»). PLAN §9.5 (sin `Thread.sleep` en pruebas de concurrencia). `ACCEPTANCE-TESTS.md`, fila INV-I5 («100 corrutinas en
`Dispatchers.Default` y una barrera (`CyclicBarrier`)») y fila UT-COORDINATOR («actor único (sin carreras de estado)»). REQ-024 (multi-hilo
real: IT-12).

## Defect

§9.4 reserva los hilos reales a IT-12. Dos pruebas de la Fase 4 los usan igualmente:

- **INV-I5** (`InvInI5SingleSenderRedTest.kt`): `Executors.newFixedThreadPool(100)`, `CyclicBarrier(100)`, scope sobre
  `Dispatchers.Default`, `withTimeout` y `delay(10)` en tiempo real. La propia fila de `ACCEPTANCE-TESTS.md` exige `Dispatchers.Default` y
  la barrera, de modo que la especificación de la prueba contradice §9.4.
- **UT-COORDINATOR** (`UtCoordinatorRedTest.kt`, caso `singleActorProcessesConcurrentSendersWithoutLosingUpdates`):
  `Executors.newFixedThreadPool(8)`, tres `CountDownLatch` y `done.await(30, TimeUnit.SECONDS)` en tiempo real. Aquí la fila de
  `ACCEPTANCE-TESTS.md` no exige hilos reales: dice «actor único (sin carreras de estado)». Los hilos reales son una elección de la
  prueba, no de la especificación.

Ninguna de las dos aparece en §9.4 como excepción. La revisión del PR #29 y las validaciones de las reparaciones solo detectaron INV-I5;
UT-COORDINATOR se descubrió después, al contrastar el estatus con el código.

## Task blocked

INV-I5 (T-R.2b; dueña T-4.4) y UT-COORDINATOR (T-R.2b; dueña T-4.6b tras PLAN-DEFECT-024). Ambas siguen en rojo por `TODO` de la
implementación, así que el defecto no bloquea el RED, pero fija cómo se escribirán en verde y si pueden pasar `flaky-check.sh` (T-5.6).

## Opciones

A. **Excepción explícita en §9.4**: añadir INV-I5 (y, si se mantiene la concurrencia real, UT-COORDINATOR) junto a IT-12 como pruebas con
   hilos reales, con la salvaguarda de que no usan tiempo real como aserción (solo cotas superiores) y de que van en `flaky-check.sh`.
   Coherente con la fila de INV-I5, que ya exige `Dispatchers.Default` y barrera.
B. **Mover la(s) prueba(s) a `integrationTest`** junto a IT-12 (multi-hilo real). Cambia la dueña, la clase de prueba (U → I) y los
   contratos de `ACCEPTANCE-TESTS.md` y `TRACEABILITY.md`.
C. **Reescribir con tiempo virtual**: N `launch` sobre `StandardTestDispatcher(testScheduler)`, sin barrera ni pool. Cumple §9.4, pero
   pierde la concurrencia real que INV-I5 pide de forma expresa. Para UT-COORDINATOR es viable, porque su fila no exige hilos reales;
   la serialización del actor sigue ejercitada, aunque no con carreras reales.

## Recomendación

Por prueba, sin decidir por el mantenedor:

- **INV-I5**: A (o B). La especificación pide hilos reales y barrera; C la desnaturaliza.
- **UT-COORDINATOR**: C si se acepta que «sin carreras de estado» se compruebe en tiempo virtual; A si se quiere cubrir la carrera real.
  Es la lectura que la fila no impone, y el coste de A es ampliar la excepción más allá del caso necesario.

## Estado

Resuelto y aplicado (decidido el 2026-12-17).

## Decisión (mantenedor, 2026-12-17: «Confirmo las opciones recomendadas»)

Se toma la recomendación principal de cada prueba:

- **INV-I5: opción A.** Excepción explícita en §9.4, junto a IT-12, para una prueba con hilos reales y barrera; sus esperas en tiempo real
  son solo cotas superiores y entra en `flaky-check.sh`.
- **UT-COORDINATOR: opción C.** Se reescribe `singleActorProcessesConcurrentSendersWithoutLosingUpdates` con tiempo virtual (N `launch`
  sobre `StandardTestDispatcher(testScheduler)`, sin pool ni `CountDownLatch`). No hace falta ninguna excepción para ella. La carrera
  real con hilos queda cubierta por IT-12.

Nota de interpretación: la recomendación daba A o B para INV-I5 y C o A para UT-COORDINATOR. Se ha leído la primera opción de cada una.
Si el mantenedor quería B para INV-I5 o A para UT-COORDINATOR, hay que corregir esta sección.

## Aplicado

1. §9.4 de `PLAN.md`: la excepción de hilos reales cubre IT-12 e INV-I5; el tiempo real de INV-I5 es solo cota superior de espera y
   la prueba entra en `flaky-check.sh`.
2. `UtCoordinatorRedTest.kt`: el caso `singleActorProcessesConcurrentSendersWithoutLosingUpdates` usa ocho corrutinas intercaladas con
   `yield()` sobre el scheduler de `runTest`; se quitan `Executors`, `CountDownLatch` y `TimeUnit`. Mantiene las tres aserciones
   (ningún mensaje se pierde, sin huecos, sin duplicados falsos) y la primera llamada (`start()`) sigue siendo un `TODO` fuera de toda
   aserción.
3. `InvInI5SingleSenderRedTest.kt`: el comentario de cabecera cita la excepción ya decidida en lugar de «pendiente».

Limitación asumida con la opción C: el caso de UT-COORDINATOR ya no comprueba una carrera real entre hilos, solo la serialización del
actor ante emisores intercalados; la carrera real queda a cargo de IT-12.
