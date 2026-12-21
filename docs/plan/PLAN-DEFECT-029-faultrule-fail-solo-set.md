# Plan-defect: `FaultRule.Fail` solo fija el resultado en `set`; las pruebas de fallo de lectura necesitan `get`

## Cited section

PLAN §11.2 (Anexo A, fila `FaultyL2Store`, `FaultyBus`, `FaultRule`) y `docs/plan/PLAN-DEFECT-004-faultrule-parametros.md`, tabla
«Resultado esperado por regla» (addendum de T-R.2a, 2026-12-16): `Fail(message)` ⇒ «`set` lanza `IOException(message)` y no escribe».
ACCEPTANCE-TESTS.md, filas AT-D01, AT-D12 e INV-I8 (dueña T-5.2a, source sets `acceptanceTest` e `integrationTest`). PLAN §6.4
(semántica de fallo de `get`) y §6.3 (`readL2OrMiss`, pasarela `l2Gateway.call(GET)`).

## Defect

La tabla de PLAN-DEFECT-004 define el resultado de `Fail(message)` solo para `set`. Las filas de aceptación exigen que el fallo de
L2 ocurra en `get`:

- AT-D01 (`l2ReadFailure_failOpen_callsLoader`): «`FaultyL2Store` falla en `get`; `FAIL_OPEN`».
- AT-D12 (`failClosed_readThrows`): «`FaultyL2Store` falla en `get`», con `FAIL_CLOSED`.
- INV-I8 (`INV_I8_failOpenNeverThrowsOnReads`): «`FaultyL2Store` con excepción, timeout y bytes corruptos», acción `get`.

Para `get`, la tabla no dice qué excepción lanza `Fail`, ni si la operación falla antes de leer el valor. `Delay(millis)` sí
define «cada operación» (cubre `get`), pero `Fail` se describe solo para `set`. Sin esa definición, las tres pruebas no pueden
escribirse sin inventar el comportamiento de `Fail` sobre `get`. El resto de reglas que usan las pruebas de T-5.2a
(`ReturnNotApplied`, `Delay`) sí están fijadas y no bloquean nada.

Los bytes corruptos de INV-I8 no necesitan regla nueva: se siembran directamente en el `InMemoryL2Store` (sobre de PLAN §7.2).

## Task blocked

AT-D01, AT-D12 e INV-I8 (T-5.2a). Quedan sin escribir en esta tarea de T-R.2c1 (grupo B). AT-K15, AT-K17 y AT-K18 sí se escriben,
porque no usan `Fail`.

## Opciones (decisión del mantenedor)

A. **`Fail(message)` aplica a toda operación de `L2Store`** (`get`, `set`, `delete`, `deleteByPrefix`): la operación lanza
   `IOException(message)` sin efecto. Se amplía la tabla de PLAN-DEFECT-004 con esa línea. No cambia ningún símbolo del Anexo A.
B. **Regla específica para lectura**: añadir al Anexo A una variante como `FailGet(message)` (o `Fail` con `operation: L2Operation?`)
   para `get`, con su resultado esperado. Cambia la firma de `FaultRule` (es decisión del mantenedor, PLAN-DEFECT-004 sigue
   «aplicado como propuesta, sin confirmación»).
C. Descartada: que la prueba construya su propio `L2Store` que falle en `get` (la fila pide `FaultyL2Store`, y ese doble no
   está en el Anexo A).

Recomendación: A. Es la lectura más directa de «falla» y la tabla ya aplica «cada operación» a `Delay`; B es válida si el
mantenedor quiere distinguir fallos por operación.

## Estado

Resuelto (opción A) por el mantenedor, 2026-12-20. `Fail(message)` aplica a toda operación de `L2Store` (`get`, `set`, `delete`,
`deleteByPrefix`): la operación lanza `IOException(message)` y no tiene efecto.

Esto modifica lo dicho por PLAN-DEFECT-004 (su tabla fijaba el resultado solo para `set`); el archivo 004 no se reescribe. La
ampliación consta en PLAN.md §11.2 (fila `FaultyL2Store`, `FaultyBus`, `FaultRule`) y en el KDoc de `FaultRule.Fail` en
`smart-cache-testkit/src/main/kotlin/io/github/edgar2701/smartcache/testkit/TestkitApi.kt`. La firma de `Fail` no cambia.

Pendiente: escribir AT-D01, AT-D12 e INV-I8 con esta regla (T-R.2c1 y T-5.2a; no se escriben en este cambio).

## Addendum (2026-12-20, PLAN-DEFECT-034)

Con `Fail` sobre toda operación, AT-D01 provoca dos fallos de L2 en una sola lectura: el `GET` de la lectura y el `SET` de la
escritura posterior a la carga. Por el mantenedor (PLAN-DEFECT-034, opción A), la fila de AT-D01 en ACCEPTANCE-TESTS.md pasa a
`l2Errors` = 2 tras la lectura, con exactamente un `L2Error` con `operation = GET`. La regla `Fail` no cambia. AT-D01 se escribe en
rojo en `AtD01FailOpenReadRedTest.kt` (T-R.2c1).
