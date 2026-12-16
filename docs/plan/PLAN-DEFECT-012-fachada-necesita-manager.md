# Plan-defect: la fachada Java necesita el manager (T-5.1) para ejecutar sus pruebas

## Cited section

PLAN §11 (fila T-2.5: «hasta entonces `build()` lanza `NotImplementedError` con `TODO("T-5.1")`»), PLAN §11.2 (Anexo A,
`AsyncSmartCacheManager`, `AsyncSmartCache<K, V>`, `SmartCacheManagers`); ACCEPTANCE-TESTS.md, filas AT-J05, AT-J06,
AT-J07 y UT-JAVA-FACADE.

## Defect

Las cuatro pruebas de la fachada tienen dueña T-2.5, pero su GREEN necesita el manager real, que es de T-5.1:

- **AT-J05, AT-J06, AT-J07 y UT-JAVA-FACADE** pasan por `SmartCacheManagers.builder(...)`. PLAN §11 (T-2.5) dice que su
  `build()` lanza `TODO("T-5.1")`. T-5.1 no está en el cierre de Depende de T-2.5 (que es {T-2.1, T-R.2a, T-R.1, …}). Así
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
