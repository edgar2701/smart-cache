# Plan-defect: casos de contrato CT-L2 y CT-BUS sin módulo de prueba ni JUnit definidos

## Cited section

PLAN §11.2 (Anexo A, filas `L2StoreContract` y `BusContract`: core · testFixtures), PLAN §11 (T-3.2); ACCEPTANCE-TESTS.md,
§10 (CT-L2-01…07, CT-BUS-01…05) y filas CT-L2-IM y CT-BUS-IM (testkit · test).

## Defect

Los casos de contrato son métodos de prueba con `@Test`, pero `L2StoreContract` y `BusContract` están en `testFixtures`
de core. El plugin `smartcache.kotlin-library` añade JUnit solo a `testImplementation`
(`build-logic/src/main/kotlin/smartcache.kotlin-library.gradle.kts`, líneas 57–58). Una clase abstracta con `@Test` en
`testFixtures` no compila sin declarar JUnit para esa configuración. Además, el Anexo y la tabla de §10 no dicen si los
casos viven en la fixture (y se heredan desde testkit) o se repiten como clases en `testkit/src/test`. Sin esa decisión,
no está claro dónde tiene que ir cada `@Tag("CT-L2-IM")` y cada `@Tag("RED")`.

## Evidence

- `build-logic/src/main/kotlin/smartcache.kotlin-library.gradle.kts`, líneas 57–58: solo `testImplementation(platform(...junit-bom))`
  y `testImplementation(...junit-jupiter)`.
- `smart-cache-core/src/testFixtures/kotlin/io/github/edgar2701/smartcache/TestHelpers.kt`: `L2StoreContract` y
  `BusContract` tienen solo un método abstracto (`newStore()` y `newBus()`), sin casos.

## Task blocked

T-R.2a (CT-L2-IM, CT-BUS-IM). También T-3.2.

## Opciones (decisión del mantenedor)

1. Los casos viven en `testFixtures` de core, y el plugin añade JUnit a `testFixturesImplementation` (cambio de
   build-logic; requiere su propio AT o una prueba de nivel B con fixture negativo, §9.3).
2. Los casos se escriben en `smart-cache-testkit/src/test`, como clases que extienden `L2StoreContract`/`BusContract`.
   Esto deja `testFixtures` sin tests y no toca build-logic.

## Resolución (T-R.2a, 2026-12-16)

Opción 2 aplicada. Los casos CT-L2-IM y CT-BUS-IM viven en `smart-cache-testkit/src/test` (clases `CtL2ImRedTest` y
`CtBusImRedTest`, que extienden `L2StoreContract` y `BusContract`). `testFixtures` de core no cambia y no necesita JUnit.
`smart-cache-testkit/build.gradle.kts` añade `testImplementation(testFixtures(core))` y
`testImplementation(kotlinx-coroutines-core)`: solo afecta al classpath de test, no al núcleo (M-2).
