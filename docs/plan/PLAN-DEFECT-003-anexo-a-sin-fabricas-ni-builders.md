# Plan-defect: el Anexo A no cubre fábricas ni builders de §5.2 y §5.6

## Cited section

PLAN §11.2 (Anexo A) frente a PLAN §5.2 (fábricas `smartCacheManager`, `ttlOnlyCacheManager`) y §5.6 (tablas de
`ManagerConfig.Builder`, `PubSubManagerConfig`, `TtlOnlyManagerConfig` y `CacheConfig.Builder`).

## Defect

El Anexo A declara los símbolos que las pruebas necesitan, pero no las fábricas de §5.2 ni los builders de §5.6. Sin
esas filas, la regla 8 de `check-traceability.sh` no puede comprobar que los `TODO` del esqueleto nombren una tarea del
Anexo. Según el propio Anexo (y §0.11), un símbolo ausente es un defecto del plan y se añade al Anexo antes de usarlo.

## Evidence

- `scripts/check-traceability.sh` (regla 8) reporta `TODO(T-5.1)`, `TODO(T-2.6)`, `TODO(T-5.4)` y `TODO(T-5.8)` sin fila en
  el Anexo A.
- §5.6 define las tablas de campos y sus validaciones; §11 asigna cada grupo a una tarea (T-2.2, T-2.6, T-2.7, T-4.4,
  T-4.5, T-4.6a, T-4.6b, T-5.1, T-5.2a, T-5.3, T-5.4, T-5.7b, T-5.8, T-5.9).

## Resolution

Se añaden tres filas al Anexo A (PLAN §11.2) con las tareas que §11 ya asigna a cada campo. No se cambia ningún valor ni
ninguna firma de §5.2 o §5.6. Las filas no crean decisiones nuevas: solo declaran el reparto de tareas existente.

## Task blocked

T-R.1 (regla 8 de trazabilidad y esqueleto de core y valkey).
