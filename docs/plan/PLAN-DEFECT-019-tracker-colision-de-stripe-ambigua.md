# Plan-defect: semántica de la colisión de stripe en UT-TRACKER

## Cited section

PLAN §6.3 (`InvalidationTracker`, `TRACKER_STRIPE_COUNT` = 1 024, `TRACKER_HASH_MULTIPLIER` = 31), §11.2 (Anexo A: `Ticket`,
`InvalidationTracker`); ACCEPTANCE-TESTS.md, fila UT-TRACKER.

## Defect

La fila UT-TRACKER dice: «colisión de *stripe* solo evita poblar». No dice si la colisión afecta a la validez de un *ticket*
ajeno o solo a la decisión de poblar L1. La frase admite dos lecturas que producen resultados distintos en
`isTicketValid(ticket)` tras `markKeyInvalidated`:

- Lectura 1: la colisión solo impide poblar L1 para la clave colisionada; `isTicketValid` del ticket de la otra clave no cambia.
- Lectura 2: la colisión invalida también los *tickets* de todas las claves del mismo *stripe* (conservador).

Sin decidirlo, la prueba afirmaría una de las dos y podría estar mal.

Las demás cláusulas de UT-TRACKER son claras (`markCacheInvalidated("a")` no invalida los tickets de "b"; `markAllInvalidated`
invalida todos; `floorMod` con hash negativo) y se pueden escribir, pero se escriben junto con la ambigüedad y se decide
después.

## Task blocked

T-4.2 (`InvalidationTracker`). Prueba: UT-TRACKER.

## Opciones (decisión del mantenedor)

A. **Lectura 1**: la colisión solo evita poblar. Un *ticket* ajeno sigue válido.
B. **Lectura 2**: la colisión invalida los *tickets* de todo el *stripe*. Más conservador, con más falsos negativos de población.

## Recomendación

A. Coincide con la frase literal de la fila («solo evita poblar») y con la idea de que un *stripe* es una optimización de memoria,
no un límite de correctitud.

## Estado

Pendiente de decisión. UT-TRACKER no se escribe hasta fijar la semántica.
