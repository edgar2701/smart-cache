# Plan-defect: casos de AT-C01 sin escribir (maximumWeight sin weigher; gapWindow frente a gapEpisodeWindow)

## Cited section

ACCEPTANCE-TESTS.md, fila AT-C01 (casos «`maximumWeight` sin `weigher`» y «`gapWindow` ≤ `gapEpisodeWindow`»); PLAN §5.6
(filas `gapWindow`, línea 453, y `maximumWeight` + `weigher`, línea 473); PLAN §8 (`gapEpisodeWindow` derivado, línea 754);
Anexo A (`recentGapEpisodes`, `gapEpisodeWindow`, línea 1321).

## Defect

1. **`maximumWeight` sin `weigher`.** El caso existe en ACCEPTANCE, pero en Kotlin no compila. Comprobado con el compilador:
   `CacheConfig.builder<String, String>().maximumWeight(1L, null)` da «Null cannot be a value of a non-null type
   'Weigher<String, String>'». La regla es una garantía del tipo, no un fallo en ejecución que una prueba Kotlin pueda ver.
2. **`gapEpisodeWindow`.** No es un campo configurable. §5.6 no lo define (las filas de §5.6 son `gapWindow` y
   `gapEpisodesBeforeDegrading`, líneas 452-453), y `Config.kt` no lo tiene. Sí existe como valor derivado: línea 754 («derivado;
   no configurable») y Anexo línea 1321 (`heartbeatInterval × (1 + HEARTBEAT_JITTER_RATIO)`).

## Task blocked

AT-C01 (dueño T-5.9). Caso 1 sin escribir; caso 2 escrito.

## Opciones (decisión del mantenedor)

1. **`maximumWeight` sin `weigher`.** (a) Dejarlo fuera de Kotlin y aceptar que la garantía es de tipo. (b) Probarlo desde
   Java, donde `null` sí llega (caso análogo a AT-J05). (c) Cambiar la fila de ACCEPTANCE. Recomendación: (a) con nota en la
   fila, o (b) si se quiere cubrir el contrato desde la API Java.
2. **`gapEpisodeWindow`.** (a) Escribir el caso con el valor derivado: `gapWindow` igual a `heartbeatInterval × (1 +
   HEARTBEAT_JITTER_RATIO)` debe rechazarse, porque §5.6 exige `>`. (b) Quitar la mención de la fila. Recomendación: (a); no
   hace falta cambiar la fila, porque la regla de §5.6 para `gapWindow` ya cubre ese caso.

## Resolución (T-R.2a, 2026-12-16)

- **`gapEpisodeWindow`: escrito.** El caso va dentro del único método de AT-C01, no como método nuevo, porque la regla 6 de
  `check-traceability.sh` exige un único `@Tag` por ID y módulo. Usa `SmartCacheDefaults.HEARTBEAT_JITTER_RATIO` (0.20, línea
  36 de `SmartCacheDefaults.kt`) y gapWindow = 12 000 ms con intervalo de 10 s. No hace falta cambiar ACCEPTANCE-TESTS.md.
- **`maximumWeight` sin `weigher`: sin escribir en Kotlin.** Pendiente de la opción 1. La fila de ACCEPTANCE no cambia.
