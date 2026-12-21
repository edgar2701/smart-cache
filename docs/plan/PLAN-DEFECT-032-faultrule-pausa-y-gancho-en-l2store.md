# Plan-defect: `FaultRule.Pause`, `Resume` y `Hook` no tienen semántica sobre `FaultyL2Store`; la ventana entre `isTicketValid` y `put` no tiene gancho fijado (AT-K19, INV-I1, INV-I1b, INV-I4b)

## Cited section

PLAN §6.2 (INV-I1: «vale incluso si la invalidación llega **entre** la validación del *ticket* y la inserción (INV-I1b)»; INV-I4: «Vale también frente a una carga ya validada cuando llega la degradación (INV-I4b)»). PLAN §6.3, pseudocódigo de `get(key, loader)`: `issueTicket` antes de `readL2OrMiss`; tras la carga, `if (!tracker.isTicketValid(ticket))`; después `writeL2` (`SET`) y `populateIfStillValid`, que hace `localCache.put` y luego la re-validación. PLAN §9.4 (el coordinador y la carga usan el *dispatcher* inyectado). PLAN §11, fila T-3.3 («ganchos de intercalado (INV-I1b, INV-I4b)»), y fila T-5.2b (AT-K19, INV-I1, INV-I1b, INV-I4b). PLAN §11.2, Anexo A, fila `FaultyL2Store`, `FaultyBus`, `FaultRule` (`Pause`, `Resume`, `Hook(action: () -> Unit)`). PLAN-DEFECT-004, tabla «Resultado esperado por regla» (`Pause`/`Resume`: «el bus no entrega»; `Hook`: «se ejecuta antes de entregar el mensaje»). PLAN-DEFECT-029 (`Fail` solo define `set`; mismo addendum de 004; es un hueco distinto y no se duplica aquí). ACCEPTANCE-TESTS.md, filas AT-K19, INV-I1, INV-I1b, INV-I4b; y AT-D13 y AT-D21, que ya usan ganchos sobre el `SET` de L2 con la misma falta de definición.

## Defect

El Anexo A fija las variantes de `FaultRule` y PLAN-DEFECT-004 fija su resultado, pero solo para el bus. Para `FaultyL2Store`, cuatro puntos quedan sin definir:

1. **Pausa de lectura (AT-K19, INV-I1).** La fila pide que «`FaultyL2Store` con gancho pausa la lectura de B para "42"» y que la lectura quede en curso mientras el test entrega un mensaje a B y luego la reanuda. `Pause` y `Resume` solo tienen resultado para el bus («el bus no entrega»). No se sabe si `Pause` suspende `get`, `set`, `delete` y `deleteByPrefix`, ni si se puede limitar a una clave o a una operación. Tampoco se sabe si la operación suspendida sigue en curso como corrutina (no como hilo bloqueado, que §9.4 prohíbe).

2. **Gancho de intercalado (INV-I1b, INV-I4b).** La fila pide «entregar la invalidación exactamente en el gancho» entre `isTicketValid` y `localCache.put`. En §6.3 esa ventana contiene un único punto de suspensión: `writeL2`, es decir, el `SET`. El `put` va después del `SET` y el `isTicketValid` inicial va antes de él. El Anexo A no dice:
   - a qué operación de L2 se engancha un `Hook` (`get`, `set`, o ambas);
   - si se ejecuta antes o después de aplicar la operación;
   - si la acción puede suspender. Entregar una invalidación exige `InvalidationBus.publish` o `manager.invalidate`, y ambos son `suspend`, mientras que `Hook.action` es `() -> Unit`.
   No hay ningún gancho de producción en el Anexo A que dispare exactamente entre `isTicketValid` y `put`: `internalOverrides` no lo tiene, y `InvalidationTracker` tampoco.

3. **«Afirmar que el gancho se disparó» (INV-I1).** La fila exige esa aserción. Con `Hook` como bandera es expresable, pero solo si se fija el punto 2 (a qué operación y cuándo se ejecuta).

4. **Degradación en el gancho (INV-I4b).** La fila pide «entregar degradación en el gancho». §6.3 dice que `isChannelDegraded` lo fija el coordinador, por huecos, silencio o desbordamiento. El Anexo A no tiene ningún símbolo que la inyecte directamente, y tampoco define qué secuencia de mensajes del bus (con `DropNth`, `InjectPayload` u otros) la produce ni cuántos huecos hacen falta con los parámetros de T-4.6a.

Sin estos puntos, las cuatro pruebas no pueden escribirse sin inventar la semántica de `FaultRule` sobre L2 o un símbolo de producción (§0.11, §9.3). Por la misma razón, PLAN-DEFECT-029 no escribió AT-D01 ni AT-D12 hasta fijar `Fail` sobre `get`.

## Task blocked

- **AT-K19** (`readOverlappingInvalidate_mayReturnOldButNeverKeepsIt`, T-5.2b, `acceptanceTest`): bloqueada por este defecto (punto 1). Bloqueada también por **PLAN-DEFECT-030**: la prueba depende del orden entre la lectura de B, la entrega del mensaje a B y la reanudación, y sin el *dispatcher* del manager y sin una sonda que confirme que B ya procesó el mensaje, ese orden no es determinista.
- **INV-I1** (`INV_I1_invalidationIsNotUndoneByOlderLoad`, T-5.2b, `integrationTest`): bloqueada por este defecto (puntos 1 y 3). Bloqueada también por **PLAN-DEFECT-030**, por el mismo motivo que AT-K19.
- **INV-I1b** (`INV_I1b_invalidationBetweenTicketCheckAndPut`, T-5.2b, `integrationTest`): bloqueada por este defecto (punto 2). Por su criterio de orden, PLAN-DEFECT-030 también le aplica.
- **INV-I4b** (`INV_I4b_degradationBetweenValidationAndPut`, T-5.2b, `integrationTest`): bloqueada por este defecto (puntos 2 y 4). Por su criterio de orden, PLAN-DEFECT-030 también le aplica.
- Afecta también a **T-3.3** (implementación de `Pause`, `Resume` y `Hook` sobre `FaultyL2Store`), y a **AT-D13** y **AT-D21** (T-5.3, escritas en T-R.2c2), que usan «un gancho durante el `SET`» con la misma falta de definición.

## Opciones (decisión del mantenedor)

Para el gancho de intercalado (INV-I1b, INV-I4b):

A. **Gancho de `FaultyL2Store` sobre `set`.** Definir que `FaultRule.Hook` puede filtrar por operación de L2 y que, con `set`, se ejecuta después del `isTicketValid` inicial y antes de aplicar el `SET`. La ventana entre `isTicketValid` y `put` queda cubierta por ese `SET`, sin tocar la producción. Requiere fijar si la acción puede suspender, para poder entregar la invalidación desde ella.
B. **Gancho interno de producción.** Un gancho `@InternalSmartCacheApi` en `populateIfStillValid`, justo después de la primera validación del *ticket*. Cubre la ventana exacta, sin depender del `SET`. Añade un símbolo nuevo al Anexo A, cuya firma y tarea fija el mantenedor.

Para la pausa de lectura (AT-K19, INV-I1):

C. **`Pause` y `Resume` sobre `FaultyL2Store`.** `Pause` suspende las operaciones de L2 que coincidan con un filtro (`L2Operation` y, si se quiere, la clave) hasta `Resume`. La llamada queda suspendida como corrutina, no bloquea un hilo. Se amplía la tabla de PLAN-DEFECT-004 con esa línea.
D. **Un `Hook` que suspende.** `Hook` admite una acción `suspend` y, si la acción no vuelve, la operación de L2 queda en pausa. Con un solo mecanismo se cubren la pausa de AT-K19 y el gancho de intercalado de INV-I1b. Es una sola regla en lugar de dos, pero mezcla dos semánticas.

Para la degradación (INV-I4b):

E. **Degradar con los mensajes del bus.** Fijar la secuencia de `FaultRule` del bus (`DropNth`, `InjectPayload`) y el número de huecos que basta para degradar con los parámetros de T-4.6a. La prueba queda dependiente de la lógica de detección del coordinador.
F. **Sonda de prueba en `internalOverrides`.** Un símbolo nuevo que fije el canal como degradado, de forma explícita. Es directo, pero añade una sonda que no está en el Anexo A.

Recomendación: A y C (o D, si se prefiere un solo mecanismo), con la misma definición de `FaultRule` sobre L2 que ya pide PLAN-DEFECT-029. Así `Pause`, `Resume` y `Hook` tienen una semántica única en `FaultyL2Store` y no hace falta un gancho de producción (B). Para INV-I4b, E deja la prueba atada a la detección real del coordinador; F es más directo, y su firma la fija el mantenedor. Este defecto no decide entre opciones: el mantenedor elige.

## Estado

Resuelto (opciones A y C) por el mantenedor, 2026-12-20, con estos matices:

- **A (gancho sobre `set`)**: `FaultRule.Hook(operation: L2Operation? = null, action: () -> Unit)`. En `FaultyL2Store` se ejecuta
  antes de aplicar la operación que coincide con `operation` (`null` = todas); con `set`, después del `isTicketValid` inicial y
  antes del `SET`. **Pendiente**: si la acción puede suspender, que el archivo 032 indicaba que había que fijar. El Anexo fija
  `() -> Unit` y no se ha cambiado. Ver PLAN-DEFECT-033.
- **C (pausa)**: `FaultRule.Pause(operation: L2Operation? = null, key: String? = null)`. Suspende como corrutina, hasta `Resume`,
  las operaciones de L2 que coinciden con los filtros. La clave es necesaria para AT-K19 (pausar la lectura de B para `"42"`).
  En el bus, `Pause` no filtra (sin cambio respecto a PLAN-DEFECT-004).
- **Cambio de firma**: `FaultRule.Pause` pasa de objeto a clase con parámetros por defecto. `UtFaultyRedTest` (testkit) se ajusta a
  `FaultRule.Pause()`; es solo el cambio que pide la compilación.
- Anexo A (PLAN.md §11.2), KDoc de `FaultRule` y esqueleto en `smart-cache-testkit/src/main/kotlin/io/github/edgar2701/smartcache/testkit/TestkitApi.kt`.

**INV-I4b: resuelto con E** (ver el bloque siguiente).

Pendiente de escritura (T-R.2c1 y T-5.2b): AT-K19 e INV-I1 quedan desbloqueadas por 030 y 032, y se escriben en su tarea.
INV-I1b depende además de PLAN-DEFECT-033 (suspensión de `Hook`). AT-D13 y AT-D21 (T-R.2c2) pueden usar `Hook` y `Pause` con
el mismo filtro.

Resuelto (E) por el mantenedor, 2026-12-21, para la degradación de INV-I4b (sin símbolos nuevos en el Anexo A):

- **Secuencia de reglas**: el emisor publica siete mensajes de PLAN §7.3 con `sequence` 1 a 7 por un `FaultyBus` con
  `DropNth(2)`, `DropNth(4)` y `DropNth(6)`. El coordinador de B recibe 1, 3, 5 y 7, es decir, tres huecos aislados. Antes de
  publicar los mensajes 5 y 7 el reloj virtual avanza 7 s. Los mensajes se publican dentro del gancho `Hook(SET)` (opción A).
- **Número de huecos**: tres episodios. Con los parámetros por defecto de T-4.6a, `gapEpisodesBeforeDegrading` = 3 y
  `gapWindow` = 60 s; `gapEpisodeWindow` = `heartbeatInterval` × (1 + `HEARTBEAT_JITTER_RATIO`) = 5 s × 1,20 = 6 s. Los huecos van
  separados 7 s, así que cada uno abre un episodio nuevo y los tres caben en `gapWindow`. Con dos episodios no hay `DEGRADED`
  (AT-D15); con el tercero, `GAP_STORM`.
- **Tiempo de mensaje**: `MESSAGE_MAX_AGE_MILLIS` no interviene, porque cada mensaje lleva el `sentAtEpochMillis` del instante
  en que se publica.
- **Aserción**: solo L1 (la entrada no permanece). `InternalOverrides` no da acceso a `isChannelDegraded`; una sonda para eso
  sería la opción F, descartada.
- **Prueba**: INV-I4b en `smart-cache-core/src/integrationTest/.../api/InvI4bDegradationBetweenValidationAndPutRedTest.kt`.

Motivo de E sobre F: la degradación sale de la detección real del coordinador (D-19), sin una sonda que fije el canal como
degradado, y no añade símbolos al Anexo A. La prueba queda atada a esa detección, como advierte la opción E.

## Addendum (2026-12-20, PLAN-DEFECT-035, punto 2)

Por el mantenedor (PLAN-DEFECT-035, opción A): `FaultRule.Pause` sobre `get` suspende **después** de aplicar la operación; el resultado
de L2 queda retenido hasta `Resume`. Así la lectura de B ya tiene el valor viejo de L2 cuando queda pausada, como exigen AT-K19 e INV-I1.
Para `set`, `delete` y `deleteByPrefix` no hay decisión. El KDoc de `FaultRule.Pause` y PLAN §11.2 lo reflejan.

Addendum (PLAN-DEFECT-033, punto 1): `FaultRule.Hook` pasa a `action: suspend () -> Unit` (opción B). El gancho de INV-I1b y los de
AT-D13 y AT-D21 pueden publicar una invalidación desde la acción.
