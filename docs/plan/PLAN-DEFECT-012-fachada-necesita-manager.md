# Plan-defect: la fachada Java necesita el manager (T-5.1) para ejecutar sus pruebas

## Cited section

PLAN §11 (fila T-2.5: «hasta entonces `build()` lanza `NotImplementedError` con `TODO("T-5.1")`»), PLAN §11.2 (Anexo A,
`AsyncSmartCacheManager`, `AsyncSmartCache<K, V>`, `SmartCacheManagers`); ACCEPTANCE-TESTS.md, filas AT-J05, AT-J06,
AT-J07 y UT-JAVA-FACADE.

## Defect

Las cuatro pruebas de la fachada tienen dueña T-2.5, pero su GREEN necesita el manager real, que es de T-5.1:

- **AT-J05, AT-J06, AT-J07 y UT-JAVA-FACADE** pasan por `SmartCacheManagers.builder(...)`. PLAN §11 (T-2.5) dice que su
  `build()` lanza `TODO("T-5.1")`. T-5.1 no está en el cierre de Depende de T-2.5 (que es {T-2.1}, PLAN §11). Así
  que el RED que falla por ese `TODO` no es válido según §9.3.
- **AT-J06 y AT-J07** usan `FakeSmartCache` «desde la fachada». Para eso hace falta construir un `AsyncSmartCache` a partir
  de un `SmartCache`, y el Anexo A no declara ese constructor ni el adaptador.

## Evidence

- PLAN §11, fila T-2.5: «hasta entonces `build()` lanza `NotImplementedError` con `TODO("T-5.1")`».
- PLAN §11, fila T-2.5, `Depende` = {T-2.1}; el cierre no incluye T-5.1.
- `smart-cache-core/src/main/kotlin/io/github/edgar2701/smartcache/api/java/AsyncApi.kt`: `SmartCacheManagers` y
  `AsyncSmartCache` sin constructor de adaptador en el Anexo.

## Task blocked

T-R.2a (AT-J05, AT-J06, AT-J07, UT-JAVA-FACADE). También T-2.5 al implementarse.

## Opciones (decisión del mantenedor)

1. Asignar estas pruebas a T-5.1 (su GREEN necesita el manager) y dejar en T-2.5 solo las que no lo necesitan, si las hay.
2. Añadir a T-2.5 un `Depende` de T-5.1. Revisar antes que no cree un ciclo.
3. Añadir al Anexo A el adaptador `AsyncSmartCache` sobre un `SmartCache` (con su dueña T-2.5), para que AT-J06 y AT-J07
   puedan usar `FakeSmartCache` sin el manager.

## Resolución (T-R.2a, 2026-12-16)

Aplicado (opción 1): AT-J05, AT-J06, AT-J07 y UT-JAVA-FACADE pasan a dueño T-5.1. T-5.1 ya tenía T-2.5 en `Depende`, así que
no hace falta añadirlo (opción 2 descartada). Están escritas en rojo en `JavaFacadeRedTest`. La primera llamada de cada una
es `SmartCacheManagers.builder` (TODO T-2.5).

Desviación: AT-J06 y AT-J07 no usan `FakeSmartCache`. La API pública no permite inyectar un `SmartCache`, y el adaptador de
la opción 3 no está en el Anexo A. Usan `SmartCacheManagers` con dobles de `RedStubs`. Pendiente: decidir si se añade el
adaptador al Anexo (opción 3). Si se añade, las pruebas pueden volver a `FakeSmartCache` sin cambiar sus IDs.

AT-J05 compila un fuente Java contra la API pública con un classpath sin kotlin-stdlib, comprueba que el bytecode no
referencia `kotlin/`, y comprueba que sin `keyPrefix` no compila (AT-T03).

## Corrección tras la revisión de la PR #28 (2026-12-17)

- **Dueña de AT-J06, AT-J07 y UT-JAVA-FACADE: T-5.5, no T-5.1.** Ejercen la escritura (`put`, `invalidate`, `invalidateAll`; T-5.3)
  y la lectura con *loader*, *single-flight* y `loadTimeout` (T-5.2b), que quedan fuera del cierre de T-5.1 (T-5.1 es
  ancestra de ambas). T-5.5 depende de T-5.3, que incluye T-5.2b y T-5.1 en su cierre. AT-J05 se queda en T-5.1 (solo
  compila y construye el manager). Los tres IDs siguen escritos en T-R.2a.
- **AT-J05 y `java.time.Duration`.** Los setters `l1Ttl`, `l2Ttl`, `loadTimeout` y `negativeCacheTtl` de `CacheConfig.Builder`
  solo existían con `kotlin.time.Duration` (clase en línea, nombre mangled), inutilizables desde Java. Se añaden sobrecargas
  `java.time.Duration` (dueña T-2.6, `TODO("T-2.6")`; ABI actualizada) y `JAVA_OK` las usa.
- Se elimina el `Thread.sleep` de UT-JAVA-FACADE (espera con `CountDownLatch`).
