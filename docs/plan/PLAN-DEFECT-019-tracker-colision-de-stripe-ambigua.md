# Plan-defect: semántica de la colisión de stripe en UT-TRACKER (resuelto por §6.3)

## Cited section

PLAN §6.3 (pseudocódigo normativo de `InvalidationTracker`, líneas 578-587: `issueTicket`, `isTicketValid`,
`markKeyInvalidated`, `markCacheInvalidated`, `markAllInvalidated`), §11.3 (Anexo B: `tracker`, «uno por manager», línea 1327), y la fórmula de `stripeIndexOf` en PLAN.md línea 577;
ACCEPTANCE-TESTS.md, fila UT-TRACKER.

## Defect

La fila UT-TRACKER dice «colisión de *stripe* solo evita poblar». En una primera lectura parecía admitir dos efectos sobre los
*tickets* de otras claves. El pseudocódigo de §6.3 ya lo fija: `isTicketValid` compara el contador del *stripe* del ticket, y
`markKeyInvalidated` incrementa el contador del *stripe* de la clave invalidada. Un ticket de otra clave del mismo *stripe* queda
inválido. La línea 587 del plan lo confirma: «Una colisión de *stripe* solo evita poblar L1: es segura».

No hay decisión pendiente. Esta entrada se conserva para que quede constancia del análisis.

## Resolución (T-R.2b, 2026-12-17)

Efecto de una colisión de *stripe*, según §6.3: un ticket de otra clave del mismo *stripe* queda inválido, es decir, no se puebla L1
con esa carga. Ningún ticket de otro *stripe* cambia. Así se escribe UT-TRACKER (`UtTrackerRedTest`), con la colisión encontrada entre
2 100 claves (más que los 1 024 *stripes*, así que hay al menos una).

Corrección posterior a la revisión: la primera versión de este documento proponía la lectura 1 como recomendación y la presentaba
como decisión abierta. Eso contradice §6.3; se retiró.
