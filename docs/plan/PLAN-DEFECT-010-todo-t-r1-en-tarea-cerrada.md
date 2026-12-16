# Plan-defect: TODO("T-R.1") que quedan en el código de una tarea ya cerrada

## Cited section

PLAN §0.10 (DoD, punto 7: «No queda en el código ningún `TODO("<esta tarea>")`»), PLAN §11.2 (Anexo A, filas
`FakeSmartCache`, `FakeSourceOfTruth`, `assertThrowsSuspend`, con «Implementa: T-R.1»), PLAN §11 (T-R.1, cerrada en PR #25).

## Defect

La DoD de §0.10 prohíbe que queden `TODO` de la propia tarea al cerrarla. T-R.1 se cerró con 11 `TODO("T-R.1")` en
testFixtures de core. El Anexo A dice que su columna «Implementa» de esos símbolos es T-R.1, pero T-R.1 se cerró sin
implementarlos. Así que hay dos lecturas contradictorias:

- Si la tarea que los implementa es T-R.1, la DoD punto 7 no se cumple.
- Si el `TODO` es válido, nadie los implementa, porque T-R.1 ya está cerrada.

Esto afecta a las pruebas de T-2.5 (AT-J06, AT-J07, que usan `FakeSmartCache`) y a cualquier prueba que use
`FakeSourceOfTruth` o `assertThrowsSuspend`.

## Evidence

- `grep -rn 'TODO("T-R.1")' smart-cache-core/src` devuelve 11 líneas:
  - `testFixtures/.../TestHelpers.kt:11` (`assertThrowsSuspend`);
  - `testFixtures/.../FakeSmartCache.kt:13,18,24,26,29,31,33`;
  - `testFixtures/.../FakeSourceOfTruth.kt:8,10,15`.
- PLAN.md, fila T-R.1: «Cada cuerpo no trivial es `TODO("<T-x.y>")`… cada `TODO` nombra una tarea existente».

## Task blocked

T-2.5 (AT-J06, AT-J07) y cualquier prueba que use los fakes. Afecta al cierre formal de T-R.1 (DoD punto 7).

## Opciones (decisión del mantenedor)

1. Reabrir la verificación de T-R.1 y decidir si el cierre es válido con esos `TODO`, con un ADR si cambia la regla.
2. Reasignar cada `TODO` a su tarea real (T-2.5 para `FakeSmartCache`, la que corresponda para `FakeSourceOfTruth`), y
   registrar en el Anexo A el comportamiento mínimo que el fake debe tener (ver también
   [[PLAN-DEFECT-008-local-cache-y-singleflight-sin-contrato]]).

## Resolución (T-R.2a, 2026-12-16)

Opción 2 aplicada. `FakeSmartCache` pasa a `TODO("T-2.5")` (dueña de AT-J06 y AT-J07). `FakeSourceOfTruth` pasa a
`TODO("T-5.2b")`; su comportamiento, incluido `Delay`, sigue sin definir en el plan. `assertThrowsSuspend` se implementa en
T-R.2a, porque su comportamiento está definido y lo necesitan las pruebas de esta tarea. Con esto no queda ningún
`TODO("T-R.1")` en el código.
