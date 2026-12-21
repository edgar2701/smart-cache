# Plan-defect: AT-K01 y AT-K04 usan `UserDto` como valor de caché en core, y no hay códec de `UserDto` en core

## Cited section

ACCEPTANCE-TESTS.md, filas AT-K01 («fuente devuelve `UserDto("42")`»; «ambas devuelven el DTO») y AT-K04 («devuelve DTO la 2.ª»);
convención de ACCEPTANCE-TESTS.md («`UserDto`: `data class UserDto(val id: String, val name: String)`»; «códec `StringCodec` (o
`UserDto` con el códec indicado)»). PLAN §5.5 (fragmento `snippet` del camino feliz de core: `KeyCodecs.string()` y `StringCodec()`,
valores `String`). PLAN §5.4 (códecs de core: `ByteArrayCodec`, `StringCodec`, `KeyCodecs`; el de JSON vive en `smart-cache-jackson2` y
`smart-cache-kotlinx`). PLAN §11.2, Anexo A (`UserDto`, sin códec; `TestJsonStringCodec`: `Codec<String>`, «solo para pruebas del sobre
JSON en core (AT-E01, AT-E03)»).

## Defect

Las dos filas de core que usan un DTO no indican códec, y el Anexo A no define ningún `Codec<UserDto>` para core:

- El códec de JSON de objetos está en `smart-cache-jackson2` (AT-K02/AT-J02) y en `smart-cache-kotlinx` (`jsonCodec`/`cache<K, V>`).
  Core solo tiene `ByteArrayCodec`, `StringCodec` y `KeyCodecs` (PLAN §5.4).
- `TestJsonStringCodec` es `Codec<String>` y su uso está acotado a AT-E01 y AT-E03.
- El fragmento `snippet` de §5.5, que es la base de AT-K01 («Fragmento `snippet` del §5.5»), usa valores `String` con `StringCodec()`,
  no `UserDto`.

Sin un códec para `UserDto`, AT-K01 y AT-K04 no pueden escribirse en core sin inventar la codificación de un DTO de prueba (§0.11).

## Task blocked

T-R.2c1 (grupo C1): AT-K01 y AT-K04 quedan **sin escribir**. Ambas son de T-5.2b (PLAN §11). Las demás pruebas de core con valores
no `String` (AT-K12, AT-K20, AT-K03, AT-K08) usan `StringCodec` y no se ven afectadas.

## Opciones (decisión del mantenedor)

A. **Cambiar las filas al snippet de §5.5.** AT-K01 usaría valores `String` con `StringCodec()` y el fragmento de §5.5 tal cual, que es
   lo que su enunciado llama «snippet». AT-K04 usaría `String` en lugar de `UserDto` (el resultado esperado no cambia: una
   `IOException` y luego el valor). Es un cambio de ACCEPTANCE-TESTS.md, que el mantenedor debe aprobar.
B. **Añadir un códec de prueba al Anexo A.** Por ejemplo `TestUserDtoCodec : Codec<UserDto>` en testFixtures, con `formatId = WireFormats.OPAQUE`
   y una codificación fijada en el Anexo (p. ej. `id` y `name` separados por un carácter que no aparezca en los datos de la prueba). La
   codificación la elige el mantenedor; no se inventa aquí.
C. **Mover AT-K01 y AT-K04 a `smart-cache-jackson2` (`acceptanceTest`) con `jsonCodec<UserDto>()`.** Cambia el módulo y el source set de
   dos filas (§9.2: las pruebas viven en el módulo que aporta la API). Contradice que AT-K01 sea el camino feliz de core, así que es la
   opción menos coherente con §5.5.

Recomendación: A para AT-K01, porque su enunciado ya remite al snippet de §5.5, que usa `String`; y el mismo cambio para AT-K04, para
que las dos filas de core se mantengan en core sin códec adicional. Si el mantenedor prefiere conservar el DTO, B.

## Estado

Resuelto (opción A) por el mantenedor, 2026-12-20. En ACCEPTANCE-TESTS.md, AT-K01 y AT-K04 pasan a `String` con `StringCodec()`
(fragmento `snippet` de §5.5): AT-K01 devuelve `"42"` en ambas lecturas; AT-K04 devuelve `"42"` en la segunda. El resultado esperado
no cambia. No se añade códec de `UserDto` a core ni al testFixtures, y el Anexo A no cambia. `UserDto` sigue en el testFixtures
para las pruebas de otros módulos.

Pendiente: escribir AT-K01 y AT-K04 con este contenido (T-R.2c1; no se escriben en este cambio).
