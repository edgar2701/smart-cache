# smart-cache: reglas para agentes

`PLAN.md` es la única fuente de verdad: alcance (§1), contrato (§2 y §3), decisiones (§4) y tareas (§5 y §7). Este archivo solo dice cómo trabajar.

## Alcance

- Haz solo lo que pide la tarea. Lo que §1 deja fuera no se añade, aunque parezca útil.
- Si el plan se contradice o le falta un dato, elige lo más simple que cumpla §2 y §3, corrige `PLAN.md` en la misma rama y dilo en el resumen. Si cambia el alcance, la API pública o una garantía de §3.3, para y pregunta a Edgar.
- `PLAN.md` se edita en su sitio: sin versiones, sin documentos paralelos y sin secciones de cambios.
- El código anterior se consulta con `git show 71f5797:<ruta>`. Es orientación, no contrato.

## Git

- Una rama por tarea: `t-<número>/<nombre-corto>`. Nunca se trabaja en `main` ni en `develop`.
- Commits locales sin preguntar, con `git commit -s`, en formato `tipo(ámbito): resumen [Task N]`. Sin líneas de atribución a herramientas ni nombres de modelos.
- **Solo con permiso de Edgar, cada vez:** `push`, abrir o fusionar un PR, comentar o abrir un *issue* en GitHub y borrar ramas. Una autorización no vale para la siguiente.
- **Solo Edgar:** publicar (en Maven Central o en otro repositorio), hacer público el repositorio y crear etiquetas. Ningún agente lo hace.
- Los PR van a `develop`, con *squash*. La única excepción es el PR final `develop` → `main`, con permiso de Edgar (`docs/publicacion.md`).
- Trabaja en este mismo directorio, sin *worktree*: los agentes de `.claude/agents/` no se versionan y no existirían en otro.

## Ciclo de cada tarea

1. **Escribir.** Un agente implementa: primero las pruebas y verlas fallar, después el código.
2. **Revisar.** El revisor de la tarea y los especialistas de la tabla, en solo lectura y sin ver las conclusiones de los otros.
3. **Corregir.** Los hallazgos Critical e Important (en ECC, CRITICAL y HIGH) vuelven a quien implementó, y se revisa de nuevo; los Minor (en ECC, MEDIUM y LOW) no abren rondas. Máximo 5 rondas; las dos últimas, con un agente nuevo y un modelo más capaz.
4. **Aprobar.** Una tarea se aprueba sin hallazgos Critical ni Important (en ECC, CRITICAL y HIGH). Los Minor no abren rondas: en `PLAN.md` se anotan solo los que afecten a una tarea futura, dentro de esa tarea; el resto se menciona en el resumen. Queda aprobada cuando ningún revisor mantiene un hallazgo Critical o Important y pasan los comandos de abajo. Si tras 5 rondas queda alguno, la tarea **no** está aprobada: para y explícalo.
5. **Parar.** Resume en español y corto: qué se hizo, pruebas y resultado, decisiones tomadas, hallazgos menores pendientes. No empieces la siguiente tarea hasta que Edgar lo diga.

| Tarea | Especialistas, además del revisor de la tarea |
|---|---|
| 1 | Ninguno |
| 2 | `cache-consistency-reviewer`, `ecc:kotlin-reviewer` |
| 3 | `ecc:kotlin-reviewer` |
| 4 | `cache-consistency-reviewer`, `ecc:security-reviewer` |
| 5 | `cache-consistency-reviewer`, `ecc:silent-failure-hunter` |
| 6 | `cache-consistency-reviewer`, `ecc:silent-failure-hunter` |
| 6.1 | `cache-consistency-reviewer`, `ecc:silent-failure-hunter` |
| 7 | `cache-consistency-reviewer`, `ecc:java-reviewer` |
| 8 | Ninguno |
| 9 | `ecc:security-reviewer` |
| 9.1 | `cache-consistency-reviewer`, `ecc:silent-failure-hunter` |

Si falla la compilación y no es evidente, `ecc:kotlin-build-resolver`. De `ecc:kotlin-reviewer` y `ecc:java-reviewer` se descartan los hallazgos sobre Android, Compose, Spring o Quarkus: esto es una librería JVM.

Modelos: Sonnet para implementar y revisar; Opus para `cache-consistency-reviewer`, para las rondas 4 y 5 y para implementar las tareas 5 y 6. Indica siempre el modelo al lanzar un agente. Un solo agente escribe a la vez.

## Comandos

```bash
./gradlew spotlessApply
./gradlew build
./gradlew updateKotlinAbi      # solo si cambió la API pública; revisa el diff del volcado
./gradlew checkKotlinAbi
./gradlew valkeyTest           # requiere Docker en marcha; sin él falla, no se omite
./gradlew functionalTest       # requiere Docker en marcha; sin él falla, no se omite
./gradlew -p build-logic cleanTest test
(for f in scripts/check-*.sh scripts/test/*.sh; do bash "$f" || exit 1; done)
```

No declares que algo pasa sin haberlo ejecutado en ese estado del código. Una tarea `UP-TO-DATE` no prueba nada.

## Código y pruebas

- Bytecode de Java 11, API explícita y cabecera `SPDX-License-Identifier: Apache-2.0` en cada fuente. KDoc, README y ejemplos en inglés; el plan y los ADR, en español.
- Todo lo que no esté en §2 es `internal`. Ningún tipo de GLIDE, Caffeine o kotlinx.serialization aparece en la API pública.
- Ni logs ni excepciones contienen claves, valores o contraseñas.
- Una dependencia nueva que no esté en `PLAN.md` se consulta con Edgar.
- Pruebas de tiempo con `runTest` y un `Ticker` derivado de su planificador. Sin `sleep`, sin `yield()` para sincronizar y sin repetir una prueba hasta que pase.
- En `runTest`, un `async` hijo que falla hace fallar la prueba aunque se capture en `await()`: usa `runCatching` dentro del `async`.
- No se debilita ni se borra una prueba para que pase el build.
- No subas secretos, correos personales ni rutas locales.
- Ningún agente abre, lee, copia ni modifica `~/.gradle/gradle.properties` ni claves GPG privadas (`~/.gnupg`). Las pruebas de firma usan una clave desechable en un `GNUPGHOME` temporal.
