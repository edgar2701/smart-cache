# Plan-defect: AT-D01 fija `l2Errors +1` tras una lectura fallida, pero `Fail` en toda operación de L2 hace fallar también la escritura posterior a la carga

## Cited section

ACCEPTANCE-TESTS.md, fila AT-D01 (`l2ReadFailure_failOpen_callsLoader`: «`FaultyL2Store` falla en `get`; `FAIL_OPEN`»; resultado:
«Devuelve el valor de la fuente; sin excepción; evento `L2Error`; `l2Errors` +1»). PLAN §6.3, `get(key, loader)` (`loadAndStore`):
tras la carga, `writeL2(l2Key, envelopeBytes, effectiveL2Ttl, writeMode)`. PLAN §6.3, `readL2OrMiss` y pasarela `L2Gateway` (paso 4:
«ante excepción o *timeout*, emite `L2Error(operation, errorType)`»). PLAN §6.4, fila `get` (FAIL_OPEN: «tras la carga, la escritura
en L2 da `FAILED` y L1 se puebla»). PLAN §5.6, `CacheEvent` (`L2Error`: «fallo o timeout de L2», contador `l2Errors`). PLAN §11.2,
Anexo A, fila `FaultyL2Store`, `FaultyBus`, `FaultRule`, y PLAN-DEFECT-029 opción A (`Fail` aplica a `get`, `set`, `delete` y
`deleteByPrefix`). PLAN-DEFECT-004 (tabla «Resultado esperado por regla»).

## Defect

Con la regla fijada por PLAN-DEFECT-029 (opción A), `FaultRule.Fail(message)` falla **toda** operación de `FaultyL2Store`. AT-D01
hace una sola lectura con `get(key, loader)` y FAIL_OPEN. Siguiendo §6.3, esa lectura hace lo siguiente:

1. `readL2OrMiss` llama a `l2Gateway.call(GET)`: la operación falla, se emite `L2Error(GET)` y la lectura queda como `Absent`.
2. El loader devuelve el valor (no nulo), así que `loadAndStore` llama a `writeL2(..., IF_ABSENT)`.
3. `writeL2` llama a `l2Gateway.call(SET)`: también falla por la misma regla, se emite `L2Error(SET)` y el resultado es `FAILED`.

Con la regla tal como está, después de una sola lectura `l2Errors` vale **2** (un `L2Error` de GET y otro de SET), no 1. La fila
pide `l2Errors +1` y un evento `L2Error`. Las dos cosas no pueden cumplirse a la vez: la fila o la regla de `Fail` tienen que cambiar.
El plan no fija cuál. Por eso no se escribe AT-D01 en T-R.2c1 y no se asigna el valor a mano (§0.11).

Lo que sí está fijado y no cambia: AT-D12 (`FAIL_CLOSED`, sin escritura posterior) y AT-K15/AT-K17/AT-K18, que no usan `Fail`.

## Task blocked

AT-D01 (`l2ReadFailure_failOpen_callsLoader`, dueña T-5.2a, `acceptanceTest`). Queda sin escribir. Afecta a T-5.2a (implementación de
la pasarela: qué se emite en SET cuando GET falla) y a AT-D13 y AT-D21 (T-5.3), que usan `Fail` o `Hook` sobre `set` y también cuentan
eventos.

## Opciones (decisión del mantenedor)

A. **Mantener `Fail` en toda operación (PLAN-DEFECT-029 A) y cambiar la fila.** AT-D01 comprueba que la lectura emite exactamente un
   `L2Error` con `operation = GET` y que `l2Errors` vale **2** tras la lectura (GET y SET), o bien que la lectura emite `L2Error(GET)`
   y que el valor llega sin excepción. Es el resultado que se sigue de las reglas actuales.
B. **Fallar solo `get` (PLAN-DEFECT-029 opción B, `FailGet` o `Fail` con `operation: L2Operation?`).** La escritura posterior
   funciona y `l2Errors` vale 1, como dice la fila. Cambia la firma de `FaultRule` (Anexo A) y la regla de PLAN-DEFECT-029.
C. Comprobar solo el evento `L2Error(GET)` y `l2Errors ≥ 1`. Debilita la fila (no fija el número). No se recomienda: deja sin fijar
   el comportamiento que AT-D01 quiere proteger.

Recomendación: B si el mantenedor quiere que la prueba de lectura no dependa de la escritura; A si acepta que la escritura también
falla y quiere contar ambos eventos. En cualquier caso, la fila ACCEPTANCE-TESTS.md debe quedar con el número que se elija.

## Estado

Resuelto (opción A) por el mantenedor, 2026-12-20. `Fail` se mantiene sobre toda operación de L2 (PLAN-DEFECT-029). La fila de AT-D01
en ACCEPTANCE-TESTS.md pasa a: exactamente un `L2Error` con `operation = GET` en la lectura y `l2Errors` = 2 tras ella (GET y SET de la
escritura posterior a la carga). AT-D01 se escribe en rojo en `smart-cache-core/src/acceptanceTest/.../AtD01FailOpenReadRedTest.kt`
(T-R.2c1). Anotado en PLAN-DEFECT-029.
