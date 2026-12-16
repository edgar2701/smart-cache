# Plan-defect: pruebas de tareas tempranas que dependen de piezas fuera de su cierre de Depende

## Cited section

PLAN §9.3 (una prueba RED es válida solo si falla por un `TODO` de su dueña o de su cierre de Depende), PLAN §11
(columna `Depende`), PLAN §11.2 (Anexo A); ACCEPTANCE-TESTS.md, filas AT-MSG01, AT-Z01, UT-COMPRESSOR-SPI, AT-PR01…AT-PR06
y UT-PROFILE.

## Defect

Una prueba RED válida falla por un `TODO` de su dueña o de un símbolo del cierre transitivo de su `Depende`. Varias
pruebas de tareas tempranas usan piezas que pertenecen a tareas fuera de ese cierre, así que su fallo no es válido:

- **AT-Z01 y UT-COMPRESSOR-SPI (dueña T-2.7)**. El cierre de T-2.7 es {T-2.1, T-R.2a, T-R.1 y sus dependencias}.
  Registran compresores con `CacheConfig.builder()`, cuyo `TODO` es de T-2.5. T-2.5 no está en ese cierre.
- **AT-PR01…AT-PR06 y UT-PROFILE (dueña T-2.6)**. El cierre de T-2.6 incluye T-2.1 y T-2.7, pero no T-2.5. Usan el
  mismo builder.
- **AT-MSG01 (dueña T-2.1)**. Los constructores de `Exceptions.kt` son reales y no lanzan. La prueba pasaría en
  verde antes de implementar nada, o fallaría por una aserción, no por un `TODO`. El esqueleto no tiene ningún
  `TODO("T-2.1")` que cubra la validación de longitud del mensaje.

## Evidence

- Depende (PLAN §11): T-2.5 = {T-2.1}; T-2.6 = {T-2.1, T-2.7}; T-2.7 = {T-2.1}.
- `CacheConfig.builder()` tiene `TODO("T-2.5")` en `smart-cache-core/src/main/kotlin/io/github/edgar2701/smartcache/api/Config.kt`
  (`public companion object`).
- `smart-cache-core/src/main/kotlin/io/github/edgar2701/smartcache/api/Exceptions.kt`: constructores sin `TODO`.

## Task blocked

T-R.2a (AT-MSG01, AT-Z01, UT-COMPRESSOR-SPI, AT-PR01…AT-PR06, UT-PROFILE). Cuando se implementen, T-2.1, T-2.6 y T-2.7
tendrían el mismo problema en su RED.

## Opciones (decisión del mantenedor)

1. Añadir T-2.5 al `Depende` de T-2.6 y de T-2.7, para que su builder esté en el cierre. Ver también
   [[PLAN-DEFECT-005-configuracion-no-observable]].
2. Definir en el Anexo A un stub de T-2.1 que haga fallar AT-MSG01 (por ejemplo, la validación de longitud en un punto
   interno con `TODO("T-2.1")`).

## Resolución (T-R.2a, 2026-12-16)

Opción 1 aplicada: T-2.5 añadido al `Depende` de T-2.6 y de T-2.7 (PLAN §11). Opción 2 aplicada para AT-MSG01: fila del
Anexo `checkExceptionMessage(message)` con dueña T-2.1, llamada desde `SmartCacheException`. AT-MSG01 está escrita en rojo.

AT-Z01 y UT-COMPRESSOR-SPI siguen sin escribir: el contrato de registro de compresores en `SMARTCACHE_CONFIG` tiene
contradicciones (PLAN-DEFECT-014). Las opciones 1 y 2 y el hallazgo 11 están aplicados.

**Revisión (PR #28, hallazgo 11).** La llamada a `checkExceptionMessage` queda en `init` de `SmartCacheException`. Si se
quitara hasta T-2.1, AT-MSG01 fallaría por una aserción (`IllegalArgumentException` no lanzada), no por `TODO("T-2.1")`, y
eso no es un RED válido (PLAN §9.3). El coste: en fase RED, cualquier camino que construya una excepción de la librería
falla con `NotImplementedError("T-2.1")`. Desaparece al implementar T-2.1.
