# Plan-defect: códecs de core ausentes del Anexo A

## Cited section

PLAN §11 (fila T-2.4) y PLAN §11.2 (Anexo A); ACCEPTANCE-TESTS.md, filas AT-K11 y UT-CODECS.

## Defect

La fila T-2.4 implementa `ByteArrayCodec`, `StringCodec(charset)`, `KeyCodecs` (`string`, `long`, `uuid`) y `TypeRef`.
El Anexo A no declara ninguno de los tres códecs, y el esqueleto no los tiene en `smart-cache-core/src/main`.
`TypeRef` existe solo como clase abstracta sin implementación. Según §0.11, el ejecutor no puede inventar nombres ni
firmas, así que AT-K11 y UT-CODECS no se pueden escribir.

## Evidence

- `grep -rln "KeyCodecs\|ByteArrayCodec\|class StringCodec" smart-cache-core/src/main` no devuelve nada.
- `StringCodec` aparece solo en `testFixtures/.../TestJsonStringCodec.kt`, que es otra clase.
- `smart-cache-core/src/main/kotlin/io/github/edgar2701/smartcache/api/SmartCacheApi.kt`: `TypeRef` es
  `public abstract class TypeRef<T>` sin cuerpo.

## Task blocked

T-R.2a (AT-K11, UT-CODECS). Bloquea también T-2.4.

## Opciones (decisión del mantenedor)

Añadir al Anexo A las filas de `ByteArrayCodec`, `StringCodec(charset: Charset)`, `KeyCodecs` y la implementación de
`TypeRef`, con firma y dueña T-2.4, y con su `TODO("T-2.4")` en el esqueleto.

## Resolución (T-R.2a, 2026-12-16)

Opción aplicada: filas del Anexo con dueña T-2.4 para `ByteArrayCodec`, `StringCodec(charset)`, `KeyCodecs` y
`TypeRef<T>.type`. Esqueleto en `smart-cache-core/.../api/Codecs.kt` y `SmartCacheApi.kt`. AT-K11 y UT-CODECS están
escritas en rojo.

Supuesto a confirmar por el mantenedor: la fila UT-CODECS no fija la codificación de clave. La prueba usa
`Long.toString()` para `KeyCodecs.long` y `UUID.toString()` para `KeyCodecs.uuid`.

**Revisión (PR #28, hallazgos 6, 7 y 8).** `StringCodec` tiene `charset = Charsets.UTF_8` por defecto (`@JvmOverloads`), como
en §5.4. `KeyCodecs` expone `string()`, `long()` y `uuid()` como funciones con `@JvmStatic`, como en §5.4 y en los ejemplos
de Java. UT-CODECS usa `TypeRef<Map<String, @JvmSuppressWildcards List<Int>>>`; verificado con `javap`: la firma de la
clase de prueba no tiene wildcards.
