# Plan-defect: AT-K19 e INV-I1 no se escriben (su dueña T-5.2b usa `put` e `invalidate` de T-5.3, y el momento de `FaultRule.Pause` sobre L2 no está fijado)

## Cited section

PLAN §11, fila T-5.2b (dueña de AT-K19 e INV-I1) y fila T-5.3 (`put`, `invalidate`, `invalidateAll`; `Depende`: T-5.2a, T-5.2b, T-3.3,
T-R.2c2). PLAN §0.11 (si una prueba necesita un símbolo o un comportamiento que el plan no fija, el ejecutor se detiene). PLAN §9.3
(la primera llamada que falla debe ser un stub de la dueña o de su cierre). PLAN §6.3 (`get(key, loader)`: `issueTicket` antes de
`readL2OrMiss`; la lectura devuelve el valor que tenía L2 en ese momento). PLAN §6.2 y G4 (la llamada en curso puede devolver el valor viejo,
pero L1 no lo conserva). ACCEPTANCE-TESTS.md, filas AT-K19 e INV-I1. PLAN-DEFECT-032, opción C (`FaultRule.Pause(operation, key)`: «suspende
como corrutina, hasta `Resume`, las operaciones de L2 que coinciden con los filtros»). PLAN-DEFECT-004 (la pausa del bus suspende la entrega,
antes de que el mensaje llegue). PLAN-DEFECT-033 (`Hook` sin suspender; no afecta a estas dos pruebas).

## Defect

Al escribir T-R.2c1 se revisó qué pruebas de la fila pueden escribirse sin decidir nada. AT-K05, AT-K06, AT-K07, AT-K14 e INV-I6 sí se
pueden (usan `ManagerHarness`, `runTest`, `loadTimeout`, `l2TtlJitterRatio`, `inFlightLoadCount`, `l1Contains` y `cacheScopeActive`, que
el plan ya fija). AT-K19 e INV-I1 no, por dos motivos independientes.

1. **Dueña incompatible con las operaciones que usan.** Ambas tienen como dueña T-5.2b. AT-K19 llama a `A.invalidate("42")`, e INV-I1
   a `A.put("42", nuevo)`. Esas dos operaciones son de T-5.3, y T-5.3 tiene `T-5.2b` en `Depende`. Por tanto T-5.2b no puede cerrarse con
   estas pruebas en verde (su DoD exige que pasen en `ci`), y la prueba no puede ser RED válida en su dueña: la ejecución llegaría a un stub
   de T-5.3, fuera del cierre de T-5.2b.

   Opciones (decisión del mantenedor):
   - A. Mover AT-K19 e INV-I1 a T-5.3: cambia la columna `Pruebas` de T-5.2b y T-5.3 y la dueña en ACCEPTANCE-TESTS.md. La aserción no cambia.
   - B. Sembrar el valor nuevo en L2 con `l2Store.set` y publicar la invalidación con el códec de bus, sin `put` ni `invalidate`. Cambia la
     acción de las dos filas y exige fijar el mensaje que se publica.

   Recomendación: A. La publicación de una invalidación forma parte de la ruta de escritura de T-5.3.

2. **Momento de la suspensión de `FaultRule.Pause` sobre `get` (AT-K19, INV-I1).** Las dos filas exigen que el valor viejo ya esté leído de
   L2 cuando B queda pausada («valor viejo ya leído de L2»; «valor viejo en vuelo»), y que la llamada de B devuelva ese valor viejo. PLAN-DEFECT-032
   (opción C) fija que `Pause` suspende las operaciones que coinciden, pero no dice si la suspensión ocurre antes de aplicar la operación o
   después de obtener su resultado. Si ocurre antes (como la pausa del bus de PLAN-DEFECT-004, que retiene el mensaje antes de entregarlo), la
   lectura reanudada ve la clave ya escrita o borrada por A y devuelve el valor nuevo: la expectativa de G4 no se puede observar.

   Opciones (decisión del mantenedor):
   - A. `Pause` sobre `get` suspende después de aplicar la operación: la lectura ya tiene el valor de L2 y el resultado queda retenido hasta
     `Resume`. Cumple las dos filas tal como están escritas. Se añade a PLAN-DEFECT-032 y al KDoc de `FaultRule.Pause`.
   - B. `Pause` suspende antes de aplicar la operación (como `Hook` y la pausa del bus). Entonces hay que reescribir la expectativa de AT-K19 e
     INV-I1 (la lectura reanudada devuelve el valor nuevo), que es un cambio de aceptación.

   Recomendación: A, porque la fila describe el estado de B cuando se pausa.

## Task blocked

- **AT-K19** (`readOverlappingInvalidate_mayReturnOldButNeverKeepsIt`, dueña T-5.2b): bloqueada por el punto 1 (dueña) y por el punto 2 (momento de `Pause`).
- **INV-I1** (`INV_I1_invalidationIsNotUndoneByOlderLoad`, dueña T-5.2b): bloqueada por los mismos dos puntos.
- INV-I1b e INV-I4b siguen sin escribirse por PLAN-DEFECT-033 (suspensión de `Hook`) y PLAN-DEFECT-032 (degradación del canal). Este
  defecto no decide nada sobre ellas.

Escritas en T-R.2c1 mientras tanto: AT-K05, AT-K06, AT-K07, AT-K14 e INV-I6.

## Estado

Resuelto (opción A en los puntos 1 y 2) por el mantenedor, 2026-12-20.

- **Punto 1 (dueña), opción A.** AT-K19 e INV-I1 pasan a T-5.3. Cambian: la columna `Pruebas` de T-5.2b (se quitan) y de T-5.3 (se
  añaden) en PLAN §11; la dueña en ACCEPTANCE-TESTS.md; TRACEABILITY.md (§2 y §3). Como T-5.3 no tenía red propia, la prueba roja de
  ambas (la escritura en T-R.2c1) se mueve a la fila de T-R.2c2 (regla 4 de `check-traceability.sh`: una sola fila T-R.2 por prueba).
  La aserción no cambia. Las pruebas no se escriben en este cambio.
- **Punto 2 (momento de `Pause`), opción A.** `FaultRule.Pause` sobre `get` suspende después de aplicar la operación; el resultado
  queda retenido hasta `Resume`. Reflejado en PLAN §11.2, en el KDoc de `FaultRule.Pause` y en PLAN-DEFECT-032 (addendum). Para `set`,
  `delete` y `deleteByPrefix` no hay decisión.

INV-I1b e INV-I4b se tratan en PLAN-DEFECT-033 y PLAN-DEFECT-032. Este defecto no cambia nada sobre ellas.
