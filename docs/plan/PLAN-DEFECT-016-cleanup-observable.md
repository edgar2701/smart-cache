# Plan-defect: efecto de cleanUp() no observable en LocalCache (UT-LOCALCACHE)

## Cited section

PLAN §6.3 (L1 y `cleanUp()`), Anexo A (fila `LocalCache`, interfaz interna), ACCEPTANCE-TESTS.md, fila UT-LOCALCACHE
(«`cleanUp()` elimina las entradas vencidas»). Continúa PLAN-DEFECT-008.

## Defect

UT-LOCALCACHE exige que `cleanUp()` elimine las entradas vencidas. La interfaz `LocalCache` del Anexo no expone tamaño, así
que la prueba solo podía comprobar que una entrada vencida no se lee. `getIfPresent` ya lo cumple sin `cleanUp()`, así que el
efecto de `cleanUp()` no era observable (PLAN-DEFECT-008).

## Task blocked

UT-LOCALCACHE (dueño T-2.2).

## Opciones (decisión del mantenedor)

1. **`estimatedSize(): Long` como punto de observación** (`@InternalSmartCacheApi`). Coste: un método en una interfaz interna.
   Contrato a fijar en el Anexo: número de entradas, incluidas las vencidas no purgadas; `cleanUp()` las debe purgar.
2. **`cleanUp()` que devuelva el número purgado.** Coste: cambia la firma de `cleanUp` del Anexo.
3. **Probar por peso** (entradas vencidas que ocupan `maximumWeight`). Solo funciona con Caffeine real; no es una propiedad de
   la interfaz.

Elegida: la 1 (decisión del mantenedor).

## Resolución (T-R.2a, 2026-12-16)

Aplicada. `LocalCache.estimatedSize()` en `InternalApi.kt` (`@InternalSmartCacheApi`), con `TODO("T-2.2")` en
`CaffeineLocalCache`. Fila `LocalCache` del Anexo A actualizada.

UT-LOCALCACHE comprueba que, tras `cleanUp()`, `estimatedSize()` baja (dos entradas, una vencida y una viva) y que la viva
sigue leyéndose. Falla en rojo en la primera llamada, `put` (`TODO("T-2.2")`). Un solo método con el ID: no hay método nuevo.
