# Plan-defect: parámetros de FaultRule no fijados en el Anexo A

## Cited section

PLAN §11.2 (Anexo A, fila `FaultyL2Store`, `FaultyBus`, `FaultRule`).

## Defect

El Anexo lista las variantes de `FaultRule` (`Delay`, `Fail`, `DropNth`, `Duplicate`, `Reorder`, `Pause`, `Resume`,
`CutSubscription`, `RestoreSubscription`, `InjectPayload(bytes: ByteArray)`, `ReturnNotApplied`, `Hook`) sin indicar los
parámetros de `Delay`, `Fail`, `DropNth`, `Duplicate` y `Reorder`. Sin ellos, las pruebas de T-3.3 no pueden expresar el
retardo, el mensaje de fallo ni el índice del mensaje descartado.

## Provisional resolution

El esqueleto usa parámetros mínimos (`Delay(millis)`, `Fail(message)`, `DropNth(n)`, `Duplicate(n)`, `Reorder(n)`). El
mantenedor confirma o fija otros parámetros antes de T-3.3. No cambia ningún otro símbolo del Anexo.

## Task blocked

T-3.3 (`FaultRule` y sus fallos inyectados). Y T-R.2a: UT-FAULTY no se escribe hasta que se fijen sus resultados esperados
(ver el Addendum).

## Addendum (T-R.2a, 2026-12-16): UT-FAULTY sin resultados esperados

UT-FAULTY (T-3.3) no se escribe en rojo. Su fila en ACCEPTANCE-TESTS.md enumera las reglas, pero no dice qué debe ocurrir con
cada una: qué mensaje lleva `Fail`, qué mensaje descarta `DropNth(n)`, si `Reorder(n)` cambia el orden de un mensaje o de
un lote, qué se espera de `Delay(millis)`. Los parámetros de esta sección siguen pendientes de decisión. Hace falta fijar
el resultado esperado de cada regla antes de escribir la prueba.

## Resolución (T-R.2a, 2026-12-16)

Propuesta aplicada: resultado esperado por regla. Los parámetros del esqueleto (`Delay(millis)`, `Fail(message)`,
`DropNth(n)`, `Duplicate(n)`, `Reorder(n)`) no cambian.

| Regla | Resultado esperado |
|---|---|
| `Delay(millis)` | Cada operación tarda al menos `millis` ms. |
| `Fail(message)` | `set` lanza `IOException(message)` y no escribe. |
| `DropNth(n)` | El n-ésimo `set` (1-based) no se aplica; los demás sí. En el bus, el n-ésimo mensaje no se entrega. |
| `Duplicate(n)` | El n-ésimo mensaje se entrega dos veces. |
| `Reorder(n)` | Los mensajes n y n+1 se entregan en orden inverso (por mensaje, no por lote). |
| `Pause` / `Resume` | Con `Pause`, el bus no entrega; con `Resume`, se entregan los retenidos en orden. |
| `CutSubscription` / `RestoreSubscription` | El suscriptor no recibe mientras está cortado; tras restaurar, recibe los mensajes nuevos. |
| `InjectPayload(bytes)` | El mensaje entregado lleva `bytes` en lugar del original. |
| `ReturnNotApplied` | `set` con `IF_ABSENT` devuelve `false` y no escribe. |
| `Hook(action)` | `action` se ejecuta antes de entregar el mensaje. |

UT-FAULTY está escrita en rojo (`UtFaultyRedTest`, testkit) y `verifyRedIsRed` la acepta. El Anexo A (`FaultRule`) remite
a este plan-defect. No hay parámetros nuevos.
