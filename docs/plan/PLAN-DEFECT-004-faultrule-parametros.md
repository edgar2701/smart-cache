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
