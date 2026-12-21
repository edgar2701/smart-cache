# Plan-defect: `SmartCacheSettings` y la carga de `SMARTCACHE_CONFIG` fuera del Anexo A (AT-CFG01, AT-CFG02, AT-CFG03)

## Cited section

PLAN §5.2 (firma `smartCacheManager(settings: SmartCacheSettings, keyPrefix)`, PLAN.md:260); §5.5 (camino feliz con
`SmartCacheSettings.load()`, PLAN.md:368 y 377); DM-44 (PLAN.md:487 a 502: `SMARTCACHE_CONFIG`, claves cerradas, `valkey.password.env`,
`invalidation.ttlOnly.acknowledgeStaleL1`; decisión en PLAN.md:1503); §9.4 (relojes, aleatorio y dispatcher inyectables mediante
`@InternalSmartCacheApi`); §11, fila T-5.1 (PLAN.md:1167: «Carga de `SmartCacheSettings` desde `SMARTCACHE_CONFIG` (DM-44)…»); §11.2
(Anexo A, sin fila para `SmartCacheSettings`); nota de T-R.1 (PLAN.md:1110: «Hueco sin registrar: `SmartCacheSettings` (§5.2, §5.5, DM-44)»).
PLAN §0.11. ACCEPTANCE-TESTS.md, filas AT-CFG01, AT-CFG02 y AT-CFG03. PLAN-DEFECT-014 (compresores) no cubre este símbolo.

## Defect

Las tres pruebas de configuración de T-5.1 llaman a `SmartCacheSettings.load()`. Ese símbolo no está en el Anexo A (§11.2), así que
no puede aparecer en una prueba en rojo sin inventar su firma (§0.11), ni añadirse como stub sin que el Anexo lo fije (§9.3, regla 7 de
la tarea T-R.2c1). Comprobación: `grep -n "SmartCacheSettings" PLAN.md` da las líneas 260, 368, 377, 487, 1110, 1167 y 1503; ninguna es
una fila del Anexo A.

Aunque se añadiera el símbolo, la firma actual no permite escribir las pruebas tal como las describe ACCEPTANCE-TESTS.md:

1. **Sin ruta ni entorno inyectables.** `load()` lee `SMARTCACHE_CONFIG` del entorno del proceso y no recibe nada más. Una prueba no
   puede apuntar a un archivo temporal ni fijar variables de entorno en la JVM. AT-CFG01 y AT-CFG02 necesitan un archivo propio; AT-CFG03
   necesita «una variable existente» (`valkey.password.env`), y la única forma de cumplirlo sin inyección es nombrar una variable real del
   entorno del runner (p. ej. `PATH`), que no es portable.
2. **Sin canal para el log INFO.** AT-CFG02 exige que, con la confirmación, «registra el modo en INFO». `SmartCacheLogger` (Anexo A,
   T-2.1) existe, pero ningún parámetro de `load()` lo recibe, así que la prueba no puede observar el mensaje.
3. **Resultado no fijado.** Ni el Anexo ni §5.5 dicen qué devuelve `load()` (`SmartCacheSettings` como tipo, o una fábrica que lo
   construya) ni cómo se pide un archivo que no existe. Es necesario para afirmar «`IllegalArgumentException` que nombra la clave».

El archivo mínimo válido sí se deriva de la tabla de DM-44 (`valkey.endpoints`, `valkey.mode`, `valkey.username.env` salvo
`insecureForLocalDevelopment=true`, `valkey.password.env`); no es el bloqueo. El bloqueo son los puntos 1 a 3.

## Task blocked

AT-CFG01 (`unknownKey_failsAtStart`), AT-CFG02 (`ttlOnlyWithoutAcknowledgement_fails`) y AT-CFG03 (`literalPassword_isRejected`),
todas con dueña T-5.1 y su NEG. Quedan sin escribir. Las demás pruebas de T-5.1 se escriben en esta misma tarea: AT-C02, AT-C03 e INV-I7
(`smart-cache-core/src/integrationTest/kotlin/io/github/edgar2701/smartcache/api/`). De las pruebas de T-5.1 que no son de este grupo,
AT-PR02 y AT-J05 ya están escritas en T-R.2a (no hay nada pendiente). AT-CFG04 (T-10.4) no se ve afectada.

## Opciones (decisión del mantenedor)

A. **Añadir `SmartCacheSettings` al Anexo A con firma mínima y stub.** Por ejemplo, `SmartCacheSettings.load(path: Path = <ruta de
   SMARTCACHE_CONFIG>, environment: (String) -> String? = System::getenv, logger: SmartCacheLogger = SmartCacheLogger.NOOP)` (entorno y
   logger marcados `@InternalSmartCacheApi`, igual que el reloj de §9.4), con cuerpo `TODO("T-5.1")` en el esqueleto. Las tres pruebas se
   escriben en el mismo PR que la fila. Es el patrón que ya usa el proyecto para el tiempo y el aleatorio.
B. **Separar el parser.** T-5.1 expone `SmartCacheSettings.load()` como fachada sobre un parser interno, p. ej.
   `parse(properties: Properties, environment: (String) -> String?, logger: SmartCacheLogger)`. Las pruebas llaman al parser y el
   `load()` se prueba aparte. Requiere una fila nueva en el Anexo A con su dueña.
C. **Entorno real.** `load()` sin parámetros. AT-CFG01 y AT-CFG02 fijan `SMARTCACHE_CONFIG` en la tarea de Gradle (`environment(...)`), y
   AT-CFG03 usa una variable real. El punto 2 (log INFO) sigue sin resolver y hay que decidir cómo se observa el log.

Recomendación: A. Deja la ruta, el entorno y el log bajo control de la prueba sin depender del runner, y sigue el patrón de §9.4. B es
válida si el mantenedor quiere que el parser sea la unidad probada, pero añade una fila al Anexo. C no cubre el log y depende del
entorno del CI.

## Estado

Resuelto (opción A) por el mantenedor, 2026-12-20.

Aplicado:
- PLAN.md §11.2 (Anexo A): fila `SmartCacheSettings` con `load()` (camino feliz, §5.5) y la sobrecarga `@InternalSmartCacheApi`
  `load(path: Path, environment: (String) -> String? = System::getenv, logger: SmartCacheLogger = SmartCacheLogger.NOOP)`, con
  cuerpo `TODO("T-5.1")`. Fila `SmartCacheLogger`: pasa a `@InternalSmartCacheApi` (público con opt-in). Un parámetro `logger` de
  una función pública no puede tener un tipo `internal`, y la opción pide que el logger esté marcado.
- Esqueleto: `SmartCacheSettings` en `smart-cache-core/src/main/kotlin/io/github/edgar2701/smartcache/api/Config.kt`;
  `SmartCacheLogger` en `.../internal/InternalApi.kt`.
- Forma concreta: `path` es obligatorio en la sobrecarga de pruebas, así que no hay expresión por defecto para la ruta. El
  camino feliz sin argumentos es `load()`. Qué ocurre si `SMARTCACHE_CONFIG` no está definida: PLAN-DEFECT-033.

Pendiente: escribir AT-CFG01 a AT-CFG03 con esta firma (T-R.2c1; no se escriben en este cambio).
