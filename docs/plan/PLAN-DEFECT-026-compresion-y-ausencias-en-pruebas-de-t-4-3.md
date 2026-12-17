# Plan-defect: compresión y ausencias en las pruebas de T-4.3 (T-4.3, T-5.7a, T-5.7b)

## Cited section

PLAN.md, fila T-4.3: «… (Compresión, ausencias y profundidad JSON: T-5.7a y T-5.7b.)», que lista UT-ENVELOPE, AT-S04 y
UT-FUZZ-ENVELOPE; el Anexo A (§11.2), fila `Envelope`, columna «Implementa» (con el mismo texto); filas T-5.7a y T-5.7b.
ACCEPTANCE-TESTS.md, filas AT-S04, UT-ENVELOPE, UT-FUZZ-ENVELOPE y UT-ENVELOPE-EXT.

## Defect

La fila T-4.3 excluye la compresión y las ausencias, pero lista tres pruebas que las ejercitan. Revisadas las pruebas en rojo:

- UT-ENVELOPE no ejercita compresión ni ausencias.
- AT-S04 define como válidos los bits 0 (COMPRESSED) y 1 (ABSENT) y comprueba que ABSENT da `Negative`. La comprobación del
  bit 0 exige un compresor registrado.
- UT-FUZZ-ENVELOPE exige que cada uno de los seis resultados aparezca al menos una vez. `Negative` y `Absent` solo se producen
  con entradas ABSENT o nulas.

La misma fila admite los seis resultados de lectura, que incluyen `Negative`. Por tanto, la exclusión de «ausencias» no puede
aplicarse a `Negative` sin cambiar la fila o las definiciones de las pruebas.

El Anexo A repite el paréntesis en la columna «Implementa» y, además, la fila tiene una celda duplicada con el mismo texto.

## Task blocked

T-4.3 (UT-ENVELOPE, AT-S04, UT-FUZZ-ENVELOPE).

## Opciones (decisión del mantenedor)

A. **Recortar las pruebas de T-4.3 y cambiar sus definiciones.** Quitar de AT-S04 el bloque COMPRESSED y la aserción ABSENT →
   `Negative`. Quitar de UT-FUZZ-ENVELOPE la entrada ABSENT, lo que deja sin producir `Negative` ni `Absent` en T-4.3: esos
   resultados pasarían a T-5.7b o su definición debe reescribirse. Requiere cambiar las definiciones de AT-S04 y UT-FUZZ-ENVELOPE
   en ACCEPTANCE-TESTS.md.
B. **Ampliar la fila T-4.3 para aceptar los bits 0 y 1 y producir `Negative` y `Absent`.** T-4.3 clasifica un sobre con bit 0
   (`Valid` con `flags` y `compressorWireId` de la cabecera, sin descomprimir ni validar el `uvarint` ni el tamaño declarado),
   un sobre con bit 1 (`Negative`) y las entradas nulas (`Absent`). T-5.7a conserva descompresión, umbral, `uvarint`, tamaño
   declarado y profundidad; T-5.7b conserva la caché de ausencias. No cambia ninguna prueba ni ninguna definición de ACCEPTANCE.

## Recomendación

B: la fila ya admite los seis resultados, la definición de AT-S04 ya declara válidos los bits 0 y 1, y B no obliga a cambiar
ACCEPTANCE-TESTS.md. A es válida si el mantenedor prefiere que la lectura de `Negative` y `Absent` pertenezca a T-5.7b.

## Estado

Opción B confirmada por el mantenedor el 2026-12-17 («Confirmo las opciones recomendadas») y aplicada en PLAN.md (fila T-4.3 y celda
«Implementa» de la fila `Envelope` del Anexo A). La opción A (recortar las pruebas) queda descartada. Sigue abierto el punto 2 de
«Punto pendiente»: el alcance del bit 0 en AT-S04, que la confirmación de la opción no resuelve.

## Aplicado

- Fila T-4.3 de PLAN.md: alcance de los bits 0 y 1. T-4.3 es dueña de clasificar un sobre con flag ABSENT como `Negative` en la
  lectura. T-5.7b consume ese resultado para construir entradas `ABSENT` en L1/L2 y es dueña de la caché de ausencias (`put`,
  invalidación, TTL); la fila T-5.7b se ha reformulado en ese sentido, sin reclamar la clasificación.
- Anexo A, fila `Envelope`: columna «Implementa» = «T-4.3 (escritura, lectura, bits 0 y 1 en cabecera, seis resultados);
  compresión y profundidad: T-5.7a; caché de ausencias: T-5.7b». Se ha eliminado la celda duplicada, porque la tabla tiene cinco
  columnas.
- PLAN.md, nota de T-R.2b: menciona PLAN-DEFECT-026 como confirmado por el mantenedor (2026-12-17).
- Pruebas: no se ha cambiado ninguna. UT-ENVELOPE no tiene compresión ni ausencias. En UT-FUZZ-ENVELOPE, ABSENT produce `Negative`
  y `Absent`, necesarios para los seis resultados. En AT-S04, el bloque COMPRESSED se mantiene porque forma parte de la definición.

## Punto pendiente de confirmación

1. **Opción A o B.** Resuelto: el mantenedor confirmó B el 2026-12-17.
2. **Alcance del bit 0 en AT-S04.** El payload de la prueba es `0x03, 1, 2, 3`: un prefijo `uvarint` (3) bien formado seguido de
   3 bytes, con compresor identidad de `wireId` 1 registrado. La prueba solo exige `Valid`, el bit 0 activo y
   `compressorWireId == 1`. No prueba si T-4.3 valida el `uvarint` ni qué pasa con un `wireId` no registrado. La fila T-4.3 deja
   la validación del `uvarint` y del tamaño declarado a T-5.7a, y el caso de `wireId` no registrado no tiene dueña explícita en
   las filas (T-5.7a menciona `compressorWireId`). Si el mantenedor quiere que T-4.3 rechace un `uvarint` malformado o un
   `wireId` no registrado, la fila y AT-S04 deben decirlo.
