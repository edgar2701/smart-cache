# Plan-defect: la configuración resuelta no es observable ni validable

## Cited section

PLAN §5.6 (tablas de `CacheConfig.Builder`, `ManagerConfig.Builder`), PLAN §11.2 (Anexo A, filas `CacheConfig` y
`CacheConfig.Builder`), T-2.1 y T-2.6; ACCEPTANCE-TESTS.md, filas AT-C01, AT-N05, AT-PR01…AT-PR06, AT-PR02 y UT-PROFILE.

## Defect

Las pruebas de configuración necesitan leer o validar la configuración resuelta, y el esqueleto no ofrece ninguna forma
de hacerlo:

- `CacheConfig` tiene constructor privado y no expone propiedades de lectura.
- `CacheConfig.Builder` y `ManagerConfigBuilder` no tienen `build()` ni `validate()`.
- AT-PR02 usa `CacheConfig.validate(registeredCompressors = emptySet())`. Esa función no está en el Anexo A ni en el
  esqueleto.
- AT-C01 (dueña T-2.1) exige `IllegalArgumentException` con mensaje que nombra el parámetro. El esqueleto no tiene
  ningún `TODO("T-2.1")` que la prueba pueda ejercer en rojo: la validación no tiene stub.

Esto es distinto de PLAN-DEFECT-003, que pide añadir al Anexo las fábricas y los builders. Este defecto pide además
cómo se lee y se valida lo que el builder produce.

## Evidence

- `smart-cache-core/src/main/kotlin/io/github/edgar2701/smartcache/api/Config.kt`: `CacheConfig` con constructor
  `private`, sin `build`, `validate` ni propiedades.
- `grep -rn "fun validate\|registeredCompressors" smart-cache-core/src` no devuelve nada.
- ACCEPTANCE-TESTS.md, fila AT-PR02: `CacheConfig.validate(registeredCompressors = emptySet())`.

## Task blocked

T-R.2a (AT-C01, AT-N05, AT-PR01…AT-PR06, UT-PROFILE). También T-2.1 y T-2.6 al implementarse.

## Opciones (decisión del mantenedor)

1. Añadir al Anexo A un punto de lectura de la configuración resuelta (`build()` y propiedades de solo lectura) y la
   función `validate` que cita AT-PR02, con su tarea dueña y su `TODO`.
2. Alternativa: que las pruebas de configuración lean la configuración a través de un manager (`smartCacheManager`),
   lo que exige que T-5.1 esté en el cierre de Depende de T-2.6. Hoy no lo está (ver PLAN-DEFECT-007).

Relacionado: [[PLAN-DEFECT-003-anexo-a-sin-fabricas-ni-builders]], [[PLAN-DEFECT-007-duenas-fuera-de-cierre]].

## Resolución (T-R.2a, 2026-12-16)

Opción 1 aplicada. El Anexo A declara `CacheConfig.validate(registeredCompressors: Set<Int>)` (la firma ya estaba en §11,
fila T-2.6) y `build()` más las propiedades de lectura `l1Ttl`, `l2Ttl`, `profile`, `compressor`,
`minCompressionSizeBytes`, `negativeCacheTtl`, `maxValueBytes`, `loadTimeout`, `l1Limit` y `weigher` (en lugar de `maximumEntries`, sustituida tras la revisión de la PR #28, ver abajo), todas con dueña T-2.6.
Esqueleto en `smart-cache-core/.../api/Config.kt`.

Estado: aplicada. Todas las pruebas de esta decisión están escritas en rojo: AT-PR01, AT-PR03, AT-PR04, AT-PR05, AT-PR06,
AT-N05 y UT-PROFILE (T-2.6, con T-2.2 en `Depende` para `LARGE_PAYLOADS`); AT-PR02 (dueño T-5.1) y AT-C01 (dueño T-5.9)
según PLAN-DEFECT-011. Pendiente solo el caso de `maximumWeight` sin `weigher`, que no compila en Kotlin (PLAN-DEFECT-015).

**Revisión (PR #28, hallazgos 9 y 10).** La lectura `maximumEntries: Long?` no permitía comprobar el peso ni la exclusión
mutua. Ahora `CacheConfig.l1Limit` devuelve `L1Limit` (sellado: `Entries` o `Weight`, exactamente uno, `@InternalSmartCacheApi`),
y `CacheConfig.weigher` expone el `Weigher` resuelto. `CaffeineLocalCache` recibe `L1Limit`, así que no puede construirse
sin límite ni con dos. La validación de valor > 0 sigue en T-2.6 (`build()`).
