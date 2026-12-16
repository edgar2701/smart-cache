# Plan-defect: registro de compresores en SMARTCACHE_CONFIG sin contrato (AT-Z01, UT-COMPRESSOR-SPI)

## Cited section

PLAN §5.4 (compresores y `wireId`), §5.6 (tabla de `CacheConfig.Builder`: `compressor(Compressor)` es interno, DM-44,
línea 462), §5.3 (firma `smartCacheManager(settings: SmartCacheSettings, keyPrefix)`, línea 260), §6.7.5 (registro
fail-fast desde el archivo, línea 884), DM-44 (línea 487), tabla de claves de `SMARTCACHE_CONFIG` (`compressors.<wireId>`,
línea 500), §11 filas T-2.7 (línea 1142) y T-5.1 (línea 1167); ACCEPTANCE-TESTS.md, filas AT-Z01 y UT-COMPRESSOR-SPI.

## Defect

Las dos pruebas piden registrar compresores propios desde `SMARTCACHE_CONFIG` y llamar a `SmartCacheSettings.load()`.
Con lo que dice el plan, no se pueden escribir sin inventar contrato. Hay cuatro contradicciones:

1. **Dueño.** §11 asigna la carga de `SmartCacheSettings` desde `SMARTCACHE_CONFIG` a T-5.1 (línea 1167: «Carga de
   `SmartCacheSettings` desde `SMARTCACHE_CONFIG` (DM-44): claves cerradas, `invalidation.mode` y su confirmación,
   compresores»). La opción confirmada asigna el stub `SmartCacheSettings.load()` a T-2.7, cuyo `Depende` es {T-2.1, T-2.5}
   (línea 1142). T-2.7 no tiene el archivo en su alcance.
2. **Formato del valor.** La tabla de claves (línea 500) define el valor de `compressors.<wireId>` como «nombre integrado
   (`lz4`)», y añade «wireId 1 solo admite `lz4`». No hay forma de nombrar un compresor propio (`wireId` 3..255). AT-Z01
   exige aceptar 3 y 255 como compresores propios; con este formato no hay valor que escribir en el archivo.
3. **Duplicado.** Las claves `compressors.<wireId>` son únicas por `wireId` en un `java.util.Properties`: un archivo no puede
   tener dos entradas con la misma clave. El rechazo de duplicados («duplicado», en AT-Z01 y en UT-COMPRESSOR-SPI) no tiene
   representación en el archivo. La regla de unicidad por manager de la fila T-2.7 tampoco.
4. **Firma y vía de registro.** La línea 260 define `smartCacheManager(settings: SmartCacheSettings, keyPrefix: String)`.
   `SmartCacheApi.kt:136` tiene `smartCacheManager(l2Store, invalidationBus, keyPrefix, configure)`, y es la que usan las
   pruebas. Además, la fila de §5.6 (línea 462) marca `compressor(Compressor)` como interno (DM-44), mientras AT-Z01 registra
   «compresores propios» como objetos.

Comprobación en el repo: `SmartCacheSettings` y `SMARTCACHE_CONFIG` no aparecen en `smart-cache-core/src` (grep sin
resultados). No se añade ningún stub.

## Task blocked

AT-Z01 (`compressorContract_wireIdRangeAndUniqueness`) y UT-COMPRESSOR-SPI, ambas con dueño T-2.7. Quedan sin escribir:
21 de 23 pruebas RED están escritas.

## Opciones (decisión del mantenedor)

A. **Solo archivo, con el contrato completo** (la opción confirmada). Definir: (a) el valor de `compressors.<wireId>` para
   un compresor propio (p. ej., nombre cualificado de clase cargada por reflexión); (b) cómo se expresa el duplicado (p. ej.,
   dos entradas que resuelven al mismo `wireId`, con su rechazo); (c) el dueño de `SmartCacheSettings.load()`: T-5.1, según
   §11, o T-2.7 si se parte la fila. Después se escriben las dos pruebas en el mismo PR que el contrato.
B. **Partir por capas.** El rango de `wireId` y la regla de `OfficialCompressor` (0, 1, 2 y 256 en AT-Z01; UT-COMPRESSOR-SPI)
   se validan sobre `Compressor` en T-2.7 con una función interna (`checkWireId`, `TODO("T-2.7")`), sin archivo. La unicidad y
   el archivo quedan en T-5.1. Requiere una fila nueva en el Anexo A y partir la fila de ACCEPTANCE (dos dueños).
C. **Cambiar el contrato de ACCEPTANCE** a lo que el archivo puede expresar (solo `lz4` y rangos, sin compresores propios ni
   duplicados). Es un cambio de contrato: lo decide el mantenedor.

Recomendación: A. Es la decisión confirmada y la que alinea §6.7.5 con DM-44. Con el contrato de (a) y (b) escrito en §5.4 o
§6.7.5, las pruebas se escriben en el mismo PR.

## Resolución (T-R.2a, 2026-12-16)

**Decisión del mantenedor: opción B, registro interno en T-2.7.** Las reglas de wireId (3..255; 1 solo para
`OfficialCompressor`) y la unicidad por manager se validan en `CompressorRegistry.register(compressors: List<Compressor>)`
(`internal`, T-2.7, Anexo A). AT-Z01 y UT-COMPRESSOR-SPI prueban ese registro con objetos, sin archivo.

Esta resolución difiere de la opción B de la sección «Opciones»: aquí la unicidad queda en T-2.7 (no en T-5.1), porque es una
regla de `Compressor`, no del archivo. El archivo (`compressors.<wireId>`, DM-44) pertenece a T-5.1: T-5.1 parsea
`SMARTCACHE_CONFIG`, construye la lista de compresores y llama a `CompressorRegistry.register`. Las contradicciones 1 a 4
de arriba quedan así:

1. Dueño: `SmartCacheSettings.load()` sigue en T-5.1 (PLAN.md:1167). T-2.7 no lo implementa.
2. Formato del valor: queda sin definir para compresores propios. Es decisión de T-5.1, no bloquea las pruebas de T-2.7.
3. Duplicado: se prueba en el registro (T-2.7), no en el archivo.
4. Firma: `smartCacheManager(settings, keyPrefix)` (PLAN.md:260) sigue sin resolverse; es de T-5.1.

Pruebas: `AtZ01CompressorContractRedTest` (api) y `UtCompressorSpiRedTest` (internal), ambas con `TODO("T-2.7")`.
