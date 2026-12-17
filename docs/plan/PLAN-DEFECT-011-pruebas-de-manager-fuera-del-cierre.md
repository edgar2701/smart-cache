# Plan-defect: pruebas de configuración que necesitan piezas de T-5.x o de T-2.2 fuera de su cierre de Depende

## Cited section

PLAN §9.3 (una prueba RED es válida solo si falla por un `TODO` de su dueña o de su cierre de Depende), PLAN §11
(T-2.1, T-2.2, T-2.6, T-2.7, T-5.1, T-5.7b), PLAN §5.5 y §5.6; ACCEPTANCE-TESTS.md, filas AT-C01, AT-N05, AT-PR02, AT-PR05,
AT-PR06, AT-Z01, UT-COMPRESSOR-SPI y UT-PROFILE.

Relacionado con PLAN-DEFECT-005 (lectura de la configuración) y PLAN-DEFECT-007 (dueñas fuera de cierre). Este defecto
no lo cubren esos dos: aparece al escribir las pruebas de T-2.6 y T-2.7.

## Defect

Ocho pruebas cuya dueña es una tarea temprana necesitan piezas que pertenecen a tareas fuera de su cierre de Depende.
Sin esas piezas no se puede escribir su RED válida, ni su GREEN al implementar la dueña:

- **AT-N05 y AT-PR06** (dueña T-2.6). Usan `negativeCacheTtl(...)`, cuyo `TODO` es de **T-5.7b**. T-5.7b no está en el
  cierre de T-2.6.
- **AT-PR02** (dueña T-2.6). Su caso negativo exige que una caché que pide un compresor no registrado lance
  `IllegalStateException`. Eso ocurre dentro de `cache(...)` del manager (**T-5.1**), fuera del cierre de T-2.6.
- **AT-Z01 y UT-COMPRESSOR-SPI** (dueña T-2.7). Exigen unicidad de wireId «por manager» (PLAN T-2.7). Para registrar
  dos compresores hace falta el manager (**T-5.1**), fuera del cierre de T-2.7.
- **AT-C01** (dueña T-2.1). Sus casos mezclan validaciones de caché (T-2.1 y T-2.6) con validaciones de manager
  (`keyPrefix`, `heartbeatTimeout`, `startTimeout`, `gapWindow`, `l2FailuresToOpen`, `invalidateAllTimeout`: T-5.1,
  T-4.5, T-4.6a, T-4.6b, T-5.9). Un caso que pasa por una de esas funciones no falla por un `TODO` de T-2.1.
- **AT-PR05 y UT-PROFILE** (dueña T-2.6). Leen los campos de `LARGE_PAYLOADS`, que exige `maximumWeight` (dueña **T-2.2**).
  T-2.2 no está en el cierre de T-2.6.

## Evidence

- PLAN §11, fila T-2.6: `Depende` = {T-2.1, T-2.5, T-2.7} tras PLAN-DEFECT-007. T-2.2 y T-5.1 no aparecen en el cierre.
- PLAN §11, fila T-2.7: `Depende` = {T-2.1, T-2.5}. T-5.1 no aparece.
- `smart-cache-core/src/main/kotlin/io/github/edgar2701/smartcache/api/Config.kt`: `negativeCacheTtl(ttl)` = `TODO("T-5.7b")`;
  `maximumWeight(weight, weigher)` = `TODO("T-2.2")`.

## Task blocked

T-R.2a: AT-C01, AT-N05, AT-PR02, AT-PR05, AT-PR06, AT-Z01, UT-COMPRESSOR-SPI, UT-PROFILE.

## Opciones (decisión del mantenedor)

1. Añadir T-2.2 al `Depende` de T-2.6. Así `LARGE_PAYLOADS` queda cubierto en AT-PR05 y UT-PROFILE. No resuelve el resto.
2. Mover la dueña de los casos que dependen de manager a T-5.1 (AT-PR02 caso negativo, AT-Z01 unicidad, UT-COMPRESSOR-SPI
   duplicado), o partir cada fila en casos de caché (dueña T-2.x) y de manager (dueña T-5.x).
3. Mover `negativeCacheTtl` a T-2.6 en el Anexo, o añadir T-5.7b al `Depende` de T-2.6 (ojo: T-5.7b depende de T-2.6).
4. Partir AT-C01 entre T-2.1 (validaciones de caché) y T-5.1 (validaciones de manager).

## Resolución (T-R.2a, 2026-12-16)

Aplicado:
- **Opción 1:** T-2.2 añadido al `Depende` de T-2.6. AT-PR05 y UT-PROFILE leen `LARGE_PAYLOADS` con `maximumWeight`.
- **Opción 3:** el setter `negativeCacheTtl` pasa a dueño T-2.6 (`Config.kt` y Anexo A). Su comportamiento sigue siendo de
  T-5.7b. AT-N05 y AT-PR06 quedan en T-2.6.
- **Opción 2 (parcial):** AT-PR02 pasa a T-5.1, y T-5.1 añade T-2.6 y T-2.7 a `Depende`.
- **Opción 4, con cambio:** AT-C01 pasa a dueño T-5.9, la última tarea de manager que valida configuración. No se parte la
  fila: partirla exige IDs nuevos en ACCEPTANCE-TESTS.md, que es contrato. `verifyRedIsRed` acepta su RED.

Estado tras la implementación de T-R.2a (2026-12-16):
- **Dos pruebas de compresores (T-2.7): escritas.** AT-Z01 y UT-COMPRESSOR-SPI prueban el registro interno
  `CompressorRegistry` (decisión B de PLAN-DEFECT-014). La carga desde `SMARTCACHE_CONFIG` queda en T-5.1.
- **AT-C01, caso `gapWindow ≤ gapEpisodeWindow`: escrito.** `gapEpisodeWindow` no es configurable (derivado,
  PLAN línea 754); el caso usa el valor derivado y la regla de §5.6 para `gapWindow` (PLAN-DEFECT-015). Sin cambio en ACCEPTANCE.
- **AT-C01, caso `maximumWeight` sin `weigher`: sin escribir en Kotlin.** No compila (comprobado con el compilador). Decisión
  del mantenedor en PLAN-DEFECT-015.

## Decisión del mantenedor (2026-12-17)

Ratificada en la revisión de la PR #28: se mantiene lo decidido y aplicado en este documento, sin cambios de contenido.

## Corrección tras la revisión de la PR #28 (2026-12-17)

AT-C01 (dueña T-5.9) ejerce `CacheConfig.Builder.schemaVersion`, que es `TODO("T-5.4")` y T-5.4 no estaba en el cierre de T-5.9.
Se añade T-5.4 al `Depende` de T-5.9 (T-5.4 depende de T-5.3, T-3.3, T-2.6 y T-2.7, sin camino hacia T-5.9: no hay ciclo;
`check-traceability.sh` regla 3 en verde). La dueña de AT-C01 no cambia.
