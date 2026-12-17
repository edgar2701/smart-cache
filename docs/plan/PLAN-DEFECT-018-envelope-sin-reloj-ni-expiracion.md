# Plan-defect: lectura de sobres sin reloj ni expiración observable (UT-ENVELOPE, UT-FUZZ-ENVELOPE)

## Cited section

PLAN §7.2 (sobre de valor: `expiresAtEpochMillis` 0 = sin expiración, `remainingTime = Duration.INFINITE`; resultado `Expired`),
§11.2 (Anexo A: `Envelope.read`, `EnvelopeReadResult.Valid`); ACCEPTANCE-TESTS.md, filas UT-ENVELOPE y UT-FUZZ-ENVELOPE.

## Defect

En el esqueleto (`InternalApi.kt`):

- `Envelope.read(bytes, codecFormatId, maxValueBytes, compressors)` no recibe reloj. Sin reloj no se puede decidir si un sobre
  ha expirado.
- `EnvelopeReadResult.Valid(payload, remaining, flags, compressorWireId)` no expone `expiresAt` ni `remainingTime`.

Con esa firma:

- UT-ENVELOPE no puede comprobar «`expiresAt = 0` ⇒ `INFINITE`», ni la rama `Expired`.
- UT-FUZZ-ENVELOPE exige «cada uno de los seis resultados aparece al menos una vez». `Expired` no se puede producir, así que la
  prueba no puede pasar con esta firma aunque el código sea correcto.

## Task blocked

T-4.3 (`Envelope`). Pruebas: UT-ENVELOPE (cláusula de expiración) y UT-FUZZ-ENVELOPE (completa).

## Opciones (decisión del mantenedor)

A. **Reloj como parámetro y `remainingTime` en `Valid`.** `read(bytes, codecFormatId, maxValueBytes, compressors, nowEpochMillis: Long)`;
   `Valid` lleva `remainingTime: Duration` (`Duration.INFINITE` si `expiresAt` = 0) y `Expired` se decide con `nowEpochMillis`.
   Nota de nombres: `Valid` ya tiene un campo `remaining: ByteArray` (bytes restantes de la entrada, `InternalApi.kt:184`). El
   tiempo restante no puede llamarse `remaining`; por eso la opción usa `remainingTime`.
B. **Reloj por `WallClock` inyectable** en lugar de `Long`. Coherente con `WallClock` (T-2.1), pero obliga a pasar un objeto
   por cada lectura.
C. **Dejar la expiración fuera de `Envelope`** (la decide la L1/L2 de T-5.2a). UT-ENVELOPE pierde la cláusula y UT-FUZZ-ENVELOPE
   se reescribe sin `Expired`. Esto cambia el contrato de ACCEPTANCE: decisión del mantenedor.

## Recomendación

A. Es la firma mínima que hace comprobables las dos cláusulas sin cambiar ACCEPTANCE. B es válida, pero el `Long` es lo que el
sobre ya guarda. C reduce el contrato, pero requiere cambiar dos filas de ACCEPTANCE.

## Resolución (T-R.2b, 2026-12-17)

**Decisión del mantenedor: opción A.** `Envelope.read(bytes, codecFormatId, maxValueBytes, compressors, nowEpochMillis: Long)`;
`EnvelopeReadResult.Valid` añade `remainingTime: Duration` (`Duration.INFINITE` si `expiresAt` = 0); `Expired` se decide con
`nowEpochMillis`. Aplicado en `InternalApi.kt`, en la fila `Envelope` de la §11.2 Anexo A (PLAN.md; la fila `InvalidationTracker` está justo encima, no es la citada) y en `readL2OrMiss` (PLAN.md, §6.3, pseudocódigo de lectura L2).

Pruebas escritas en rojo: UT-ENVELOPE (`UtEnvelopeRedTest`, con round-trip binario y JSON, expiración y daños) y UT-FUZZ-ENVELOPE
(`UtFuzzEnvelopeRedTest`, con los seis resultados garantizados por entradas concretas y el resto por mutación). `EnvelopeFixtures`
construye los sobres byte a byte.
