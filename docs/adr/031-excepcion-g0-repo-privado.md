# ADR-031: Excepción temporal a G0 mientras el repositorio es privado
Estado: Aceptado
Fecha: 2026-12-10
Ámbito: T-0.2 (GATE G0) y las tareas que dependen de él en cadena (T-0.3 a T-0.9). No cambia ninguna decisión de PLAN §14 ni la forma de la protección de `main` (ADR-008).

## Contexto / pregunta
G0 (PLAN §11, T-0.2) exige el ruleset de `main` (§2), el check `DCO` y el check `ci` requeridos, y la verificación de §2 con `scripts/verify-repo-protection.sh`. Según §11, T-0.3 a T-0.9 dependen de T-0.2 en cadena, así que ninguna puede empezar mientras G0 no se cumpla.

El repositorio es privado y está en una cuenta personal con plan gratuito. El plan dispone que sea privado durante el desarrollo y que se haga público solo al abrir el PR final `develop` → `main` (§0.12, punto 6). Medido el 2026-12-10, la API de rulesets y la de protección de `main` devuelven HTTP 403. El mantenedor atribuye ese resultado al plan gratuito; la causa exacta no se verificó por separado. Mientras el repositorio sea privado, G0 no se puede cumplir con el plan actual.

Pregunta: cómo avanzar con T-0.3 a T-0.9 sin cumplir G0 durante el desarrollo, sin perder la protección antes del cierre de 0.1.0.

## Alternativas evaluadas (≥ 2) y criterios
Criterios: coste económico, exposición pública de trabajo sin cerrar, cumplimiento del plan y riesgo de fusionar sin revisión.

A. **Contratar un plan de pago** que permita rulesets en repositorios privados. Cumple G0 tal como está escrito. Tiene un coste económico (no cuantificado en este ADR) y no aporta nada al proyecto distinto de los rulesets.

B. **Hacer público el repositorio ya.** Permite rulesets y DCO en el plan gratuito. Expone la fase de diseño antes de tiempo y contradice §0.12, punto 6, que reserva la publicación al PR final para el revisor externo.

C. **Excepción documentada** (este ADR): avanzar T-0.3 a T-0.9 en `develop` con controles compensatorios de proceso, y cumplir G0 completo antes del cambio a público. Coste cero. El riesgo es que un `push` a `develop` no queda bloqueado técnicamente durante el desarrollo; se mitiga con los controles de la sección de decisión.

**Elegida: C**, por decisión del mantenedor (2026-12-10).

## Método
Comandos ejecutados el 2026-12-10 contra el repositorio privado (`<owner>/<repo>` = propietario y nombre del repositorio):
```
gh api -i repos/<owner>/<repo>/rulesets                  → HTTP 403
gh api -i repos/<owner>/<repo>/branches/main/protection  → HTTP 403
```
Entorno: macOS, `gh` CLI autenticado con la cuenta del mantenedor, plan gratuito. Sin hostnames, rutas ni datos personales.

## Resultado
- Ambas consultas devuelven 403: G0 no se puede cumplir en el repositorio privado con el plan actual.
- Según PLAN §11, T-0.3 a T-0.9 dependen de T-0.2; la excepción solo afecta a esa dependencia para esas tareas.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
1. **Excepción.** Mientras el repositorio sea privado, T-0.3 a T-0.9 pueden ejecutarse sin que T-0.2 esté cerrada. Es una excepción a `Depende = T-0.2` de §11 solo para esas tareas. Ningún otro `Depende` cambia.

2. **Pendiente de T-0.2 hasta el cambio a público.** Se hace entonces, en este orden: ruleset de `main` y de los tags `v*` (§2); check `DCO` y check `ci` requeridos; merge por squash; secret scanning, push protection, Dependabot alerts, code scanning y private vulnerability reporting, los que exige el plan; `GITHUB_TOKEN` de solo lectura y aprobación de workflows externos; las comprobaciones manuales de `docs/publicacion.md` (sustituyen a `scripts/verify-repo-protection.sh`, que no existe); ADR-006 y ADR-008 en estado Aceptado; y la prueba (1) de T-0.2, con un PR de prueba fusionado sin bypass y con `ci` y `DCO` bloqueando hasta pasar. El 2FA de la cuenta es un ajuste personal que no depende del plan y lo confirma el mantenedor aparte. Mientras el repositorio sea privado, ningún ajuste de GitHub se da por cumplido aunque esté activo.

3. **Controles compensatorios** (obligatorios en cada PR de Fase 0 mientras el repositorio sea privado):
   a. Ningún PR se fusiona a `main`. Cada PR de tarea va a `develop` con squash (§0.12, punto 5).
   b. El mantenedor confirma cada PR y cada fusión en el momento (§0.12, punto 3, b y c). Una aprobación anterior no sirve para la siguiente.
   c. `ci` debe estar en verde antes de fusionar. El revisor lo comprueba en el PR.
   d. DCO: cada commit del PR debe llevar `Signed-off-by`. El revisor lo comprueba con:
      ```
      git rev-list origin/develop..HEAD | while read -r c; do git show -s --format=%B "$c" | grep -q '^Signed-off-by: ' || echo "FALTA DCO: $c"; done
      ```
      Sin salida = correcto. Sustituye a la parte de DCO del punto 9 de §0.10 hasta que el check `DCO` sea requerido.
   e. Correos: `git log --format='%ae %ce' origin/develop..HEAD` solo puede mostrar `@users.noreply.github.com` en autor y committer, salvo la identidad noreply de GitHub en el committer de los squash que GitHub hace desde la web (enmienda 2026-12-11; criterio de T-0.1 y AT-OS10).
   f. No se hace force-push a `develop` ni a una rama que ya tenga PR abierto.
   g. Por instrucción del mantenedor (2026-12-10), la confirmación de cada commit local de §0.12, punto 3 a, se sustituye por la confirmación de cada PR (punto 3 b). Los commits locales en la rama de la tarea los hace el orquestador.

4. **Cambio a público.** Antes del PR final `develop` → `main`, el mantenedor completa T-0.2. G0 se da por cumplido solo cuando esas comprobaciones manuales dan lo esperado sobre el repositorio público y la prueba (1) queda documentada. El PR final no se fusiona antes.

5. **Límites.** S-1 y S-2 conservan su `Depende` con T-0.2 y no empiezan hasta cumplir G0 o hasta un ADR posterior que lo cambie. T-R.1 (depende de T-0.9) no se ve afectada por esta excepción.

6. **Riesgo aceptado.** Mientras el repositorio sea privado, un `push` directo a `develop` o a `main` no queda bloqueado técnicamente. Lo impide el proceso de la decisión 3.

7. **Revisión.** Este ADR está **Aceptado** desde el 2026-12-10, por decisión del mantenedor. Los PR de T-0.3 a T-0.9 pueden abrirse a partir de la fusión de este ADR en `develop`.

## Enmienda 2026-12-11: incidencias registradas
La decisión no cambia. Se registran las incidencias que la auditoría externa encontró en T-0.1 a T-0.5, sin reescribir historia.

1. **Commits directos en `develop` sin PR** (R-68). `115c8cc` y `86d2d51` (CI de T-0.1) y `cf8fd47` y `5b0bdd9` (PLAN §0.12, ramas y visibilidad). El PR #1 se cerró sin fusionar. T-0.1 solo permitía un push directo (el commit inicial). Estado: incidencia abierta; se revisa en el PR final `develop` → `main` y antes del cambio a público.
2. **Correo de committer** (R-69). Los squash desde la web dejan la identidad noreply de GitHub. Se acepta como excepción de la plataforma (punto 3e). Estado: enmienda aprobada; falta ejecutarla en T-0.9.
3. **Control 3c sin efecto** (R-67). `ci.yml` solo ejecuta un `echo`, así que «ci en verde» no verifica nada. Corregido en T-0.6: `ci.yml` ejecuta los scripts de gobernanza (AT-OS17).
4. **Aplazamientos de ADR-027** a T-0.6 (R-64, R-65, R-66, R-28). Quedan en PLAN §11, fila T-0.6.

Los issues `plan-defect` (§0.11) de estas desviaciones aún no están abiertos: requieren confirmación del mantenedor en el momento (§0.12, punto 3).

## Cambio a público (2026-12-24)
El repositorio es público. ADR-006 y ADR-008, que la decisión 2 nombra, eran del plan anterior y ya no existen.

Comprobado con las órdenes de `docs/publicacion.md` (paso 5):
- Ruleset de `main`: PR obligatorio con 0 aprobaciones; `ci` y `DCO` requeridos; solo *squash*; sin *force push*, borrado ni *bypass*.
- Ruleset de las etiquetas `v*`: sin actualización ni borrado y sin *bypass*.
- Repositorio: solo *squash merging*.
- Private vulnerability reporting, Dependabot alerts, secret scanning y push protection activos.
- `GITHUB_TOKEN` de solo lectura y aprobación de los workflows de todos los colaboradores externos.
- Code scanning con el job `codeql` de `ci.yml`; el *default setup* está sin configurar.
- El mantenedor confirma el 2FA de la cuenta.

Antes de que se activara esta protección, `main` recibió dos PR de `develop` fusionados con *merge commit* (#46 y #58). La prueba (1) de T-0.2 se hace con el primer PR a `main` posterior a esta anotación: `ci` y `DCO` deben bloquear la fusión hasta pasar, sin *bypass*.
