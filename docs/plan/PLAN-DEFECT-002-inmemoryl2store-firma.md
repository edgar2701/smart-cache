# Plan-defect: firma de InMemoryL2Store contradictoria

## Cited section

PLAN §11.2 (Anexo A, fila `InMemoryL2Store`) frente a PLAN §5.3 (snippet Java) y §5.5 (snippet Kotlin).

## Defect

El Anexo A fija `class InMemoryL2Store(clock: WallClock)`, pero los dos snippets del camino feliz llaman a
`InMemoryL2Store()` sin argumentos. Ambas partes son normativas y no pueden cumplirse a la vez.

## Evidence

- PLAN.md §11.2, fila `InMemoryL2Store`: `class InMemoryL2Store(clock: WallClock)`; el testkit define `object SystemWallClock`.
- PLAN.md §5.3 (Java): `new InMemoryL2Store()`.
- PLAN.md §5.5 (Kotlin): `smartCacheManager(InMemoryL2Store(), bus, "demo")`.

## Task blocked

T-R.1 (testkit) y T-3.2 (implementación). Los snippets de §5.3 y §5.5 son los que miden el presupuesto de T-K01 y T-J01.

## Resolution

Resuelto en el esqueleto de T-R.1 con dos constructores: `InMemoryL2Store()` (sin argumentos, reloj del sistema; es el
de los snippets de §5.3 y §5.5) e `InMemoryL2Store(clock: WallClock)` (firma del Anexo A, anotada con
`@InternalSmartCacheApi`, opt-in). El reloj no se expone como propiedad pública. El mantenedor confirma esta forma.
