# smart-cache — Plan de ejecución

> Plan **público y autocontenido**, escrito para que cualquier persona o agente lo ejecute **sin contexto previo** y con **TDD**.
> Es **un solo plan, sin versiones**. Datos externos verificados el 2026-11-23; artefactos medidos el 2026-11-28 (§3, V-20…V-25).
>
> Documentos anexos (el plan solo es completo con ellos):
> | Archivo | Contenido |
> |---|---|
> | [docs/plan/ACCEPTANCE-TESTS.md](docs/plan/ACCEPTANCE-TESTS.md) | **Fuente única** de las pruebas: ID, módulo, nivel, tarea dueña, precondición, acción, resultado esperado |
> | [docs/plan/TRACEABILITY.md](docs/plan/TRACEABILITY.md) | Matriz REQ → prueba → invariante → tarea (derivada de los dos anteriores) |
> | [RISKS.md](RISKS.md) | Riesgos con probabilidad, impacto y mitigación |

---

## 0. Cómo usar este plan (leer primero)

1. Ejecuta las tareas por ID respetando `Depende`. Una tarea = un PR (las excepciones de tamaño están marcadas).
2. **Ciclo TDD por tarea**:
   1. Mira en la columna `Pruebas` los IDs que la tarea **posee** (cada prueba tiene exactamente una tarea dueña, definida en ACCEPTANCE-TESTS.md).
   2. Si son pruebas JUnit etiquetadas `RED`: ejecuta `./gradlew :<módulo>:testRed --tests "<patrón>"` y comprueba que fallan por la razón esperada (`NotImplementedError` de un stub `TODO("<T-x.y>")` en la cadena de causas, según §9.3; nunca error de compilación ni aserción sobre código que no es un stub). Pega en el PR solo un resumen (nombres de prueba y recuento), sin rutas ni salidas completas.
   3. Implementa lo mínimo, **quita el `@Tag("RED")`** de esas pruebas en el mismo PR y ejecuta `./gradlew build`.
   4. Las comprobaciones de **nivel B** (reglas de build, scripts) no usan `RED`: se prueban con un *fixture negativo* (§9.3).
3. Una tarea termina solo si todos sus criterios pasan. Si no puedes cumplirlos, detente y reporta; no relajes el criterio ni borres la prueba.
4. Si un spike o una verificación **[VERIFICAR]** contradice el plan, **no improvises**: escribe un ADR (§13.2), marca la sección como `OBSOLETA (ver ADR-NNN)` y espera revisión del mantenedor.
5. No agregues funcionalidad fuera de §1.2. Ideas nuevas → `docs/ideas.md`.
6. Las decisiones del mantenedor están en §14. Todas las decisiones de §14 están **DECIDIDA** y ya no se discuten. Si una deja de ser válida, se registra un ADR nuevo.
7. Todo commit lleva `Signed-off-by` (`git commit -s`). Los PR de tarea se fusionan con **squash merge** en `develop` y el mensaje final conserva `Signed-off-by`; `main` no recibe merges durante el desarrollo (§0.12, punto 5). Mensaje: `<tipo>(<módulo>): <resumen> [T-x.y]` (Conventional Commits); `T-x.y` es cualquier ID de §11 (p. ej. `T-R.2a`, `T-0.8a`). Los PR de Dependabot se fusionan con squash y el mensaje final añade el `Signed-off-by` del mantenedor.
8. **Convenciones de código** (también para el pseudocódigo de este plan): nombres de variables explícitos; sin números mágicos (toda constante tiene nombre, §6.6); sin *wildcard imports*; solo APIs no deprecadas; documentación de la API pública (KDoc/Javadoc) **en inglés**.
9. Niveles de prueba: U, I, A, AD, C, CR, B (definidos en §9.2 y en ACCEPTANCE-TESTS.md); INV es una **familia** de pruebas cuyo nivel es U o I según la fila; «manual» es un tipo de fila de nivel B (AT-OS03), no un nivel. `T-R.x` son tareas de la Fase R y `ADR-` son decisiones en `docs/adr/`. Glosario de prefijos: `D-` decisión de diseño · `DM-` decisión del mantenedor · `V-` verificación de dato externo · `R-` riesgo · `S-` spike · `T-` tarea · `REQ-` requisito · `AT-/UT-/CT-/IT-/AD-/INV-` pruebas · `G1…G5` garantías · `INV-I1…I10` invariantes. "Consumidor" = quien usa la librería; `<github-user>` = el propietario del repo.
10. **Definición de terminado (DoD) de toda tarea.** El revisor del PR comprueba, en este orden, y rechaza el PR si falla cualquier punto (no hay criterios relajados ni «se arregla después»):
    1. El título cita `[T-x.y]` y el diff solo toca lo que la tarea describe (más los documentos que la propia tarea nombra).
    2. Cada prueba de la columna `Pruebas` existe **una vez** con `@Tag("<ID>")`, en el módulo y *source set* que fija ACCEPTANCE-TESTS.md, sin `@Tag("RED")`, y pasa en el job `ci`.
    3. Cada comprobación de nivel B de la tarea tiene su fixture negativo `<ID>_neg` en `build-logic/src/test` (o en `scripts/test/`), y ese fixture hace fallar la comprobación.
    4. `verifyRedIsRed` y `scripts/check-traceability.sh` están en verde.
    5. Los ADR que la tarea tiene como responsable (§13.1) están en estado **Aceptado**, con las secciones Método y Resultado completas. **Enmienda (2026-12-11, decisión del mantenedor):** un ADR puede cerrar su tarea en estado **Aceptado de forma condicional** solo si (a) cada condición está escrita en su sección de Decisión con la tarea que la resuelve y la fecha en que se fijó; (b) esa condición figura como criterio de aceptación en la fila de la tarea que la resuelve (§11); y (c) la tarea que depende de la condición no se cierra hasta resolverla. Al resolverse, el ADR pasa a **Aceptado** sin condiciones en el mismo PR. ADR-027 se acoge a esta enmienda.
    6. Se cumple cada criterio adicional escrito en la fila de la tarea (columna `Pruebas / aceptación` o `Aceptación`).
    7. No queda en el código ningún `TODO("<esta tarea>")`.
    8. Si la API pública cambió, el volcado ABI (`apiDump`) está actualizado en el mismo PR.
    9. Todos los commits llevan `Signed-off-by` y el check `DCO` está en verde.
11. **Reglas para el ejecutor cuando algo no encaja**: si una prueba de la tarea necesita un símbolo que no está en el Anexo A, o un valor que no está en §6.6, **detente** y abre un issue `plan-defect` citando la sección. No inventes nombres, constantes ni comportamientos.


### 0.12 Roles de ejecución (cómo se implementa una tarea)
1. **Una tarea en implementación a la vez** en Fase 0 y en Fase R: `gradle/libs.versions.toml`, `build-logic`, `ci.yml` y `ACCEPTANCE-TESTS.md` los tocan casi todas. **Desde la Fase 2**, las tareas de módulos independientes pueden ir en paralelo, cada una en su *worktree* y rama, solo si sus `Depende` están cerrados y no comparten archivos.
2. **Roles**. Cada rol recibe como entrada el ID de la tarea, su fila de §11, su columna `Pruebas` (ACCEPTANCE-TESTS.md) y los anexos que cite.
   - **Implementador**: ejecuta el ciclo de §0.2 para la tarea. Sale con un PR que contiene RED y GREEN y solo toca lo que la tarea describe. Base: `ecc:tdd-workflow` (o el agente `tdd-guide`).
   - **Reparador de build**: corrige errores de compilación o de Gradle con cambios mínimos. No cambia aserciones, etiquetas `RED` ni contratos. Base: `kotlin-build-resolver`.
   - **Revisor**: comprueba la DoD de §0.10 en orden y no escribe código. Base: `code-reviewer` y `kotlin-reviewer`.
   - **Revisor de seguridad**: solo en T-0.5, T-0.9, T-6.4, T-6.6, T-11.1 y T-11.2. Base: `security-reviewer`.
   - **Ejecutor de spikes**: una persona, con `valkey-server` real. Entrega el ADR con método, entorno y datos medidos (§11, Fase 1). No es un agente.
3. **Puertas humanas**: (a) antes de cada commit, el mantenedor confirma mensaje, `Signed-off-by` y correo `noreply` *(sustituido por ADR-031, decisión 3g, mientras el repositorio sea privado)*; (b) antes de cada PR, el mantenedor confirma que el PR se abre; (c) cualquier acción en GitHub (crear repo, *push*, PR, *merge*, cambiar ajustes) la confirma el mantenedor en el momento. La aprobación de un PR anterior no sirve para el siguiente.
5. **Ramas**. `develop` es la rama de integración: cada PR de tarea tiene como base `develop`. `main` no recibe merges durante el desarrollo; el cierre de 0.1.0 es un único PR `develop` → `main`, que el mantenedor revisa como último paso. La protección de `develop` se decide en T-0.2 (el ruleset de §2 es para `main`).
6. **Visibilidad del repositorio**. El repositorio es **privado** durante el desarrollo (T-0.1 a T-11.x). Se hace **público** solo al abrir el PR final `develop` → `main`, para que el revisor externo (IA gratuita, solo repositorios públicos) pueda revisarlo. Antes de ese cambio, el mantenedor confirma que no hay datos personales ni secretos en el historial (`git log --format='%ae %ce'` solo con `@users.noreply.github.com` y el escaneo de AT-OS10). El cambio de visibilidad es una acción del mantenedor en GitHub, no de un rol.
4. **Un rol no cambia el plan**. Si un contrato, símbolo o constante no encaja, abre un issue `plan-defect` (§0.11). Si un spike contradice el plan, rige §0.4.

---

## 1. Qué es y alcance

### 1.1 Qué es
**smart-cache** es una librería open source (Apache-2.0) para Kotlin y Java con caché de dos niveles, para servicios de alta concurrencia y agnóstica de framework. Su núcleo tiene 4 dependencias de runtime (M-2).

- **L1**: memoria del proceso, con Caffeine (fijo, detrás de una interfaz interna).
- **L2**: Valkey distribuido, con valkey-glide (único cliente soportado; lectura solo desde el primario).
- **Invalidación de L1 entre instancias** por pub/sub cuando un dato se modifica, se elimina o vence.

### 1.2 Incluido en 0.1.0
API Kotlin `suspend` y fachada Java (`CompletionStage`) · contrato de *loader* · *single-flight* · L1 por entradas o por peso · L2 con TTL y *jitter* · **cortacircuitos de L2** (§6.8, DM-39) · invalidación con secuencias, *heartbeat* y degradación segura · **conexión a Valkey segura por defecto**: TLS y credenciales obligatorios salvo opción explícita de desarrollo (§5.6, DM-20) · **namespace obligatorio** por aplicación (`keyPrefix`, D-39) · códecs (`ByteArray`, `String`, Jackson 2, Jackson 3) · **formatos JSON y Protobuf** (kotlinx.serialization, módulo `smart-cache-kotlinx`, DM-21) · **compresión LZ4** por caché con umbral de tamaño (módulo propio, DM-22, DM-40) · **perfiles** `SIMPLE_JSON`, `BALANCED`, `HIGH_THROUGHPUT`, `LARGE_PAYLOADS` (§5.5, DM-31) · **caché de ausencias** con TTL corto (`negativeCacheTtl`, §6.7.1, DM-24) · **modo de invalidación `TTL_ONLY`** sin pub/sub (§6.7.4, DM-25) · métricas de tiempo de codec y compresión (§8, DM-26) · observabilidad (eventos, estadísticas, OpenTelemetry) · contrato automatizado contra Valkey real en CI (DM-41) · SBOM y procedencia de los artefactos (DM-42) · BOM · testkit · publicación en Maven Central.

### 1.3 Fuera de v1 (no implementar)
Lock distribuido · `getAll`/batch · write-through/write-behind · *sharded pub/sub* · lectura desde réplicas · cifrado de valores · **firma o HMAC de valores y de mensajes del bus** (modelo de amenazas §7.4; idea en `docs/ideas.md`) · CA propia o mTLS en el *builder* de `ValkeyConnection` (se usa `fromClients`) · Kotlin Multiplatform · adaptadores para Spring/Ktor/Vert.x (posteriores a 0.1.0) · XML · propagación de MDC/trazas al *loader* · *keyspace notifications* (D-12).
**Diferido a 0.2.0 (DM-40)**: módulo `smart-cache-gson`, módulo `smart-cache-micrometer` (métricas y spans) y compresor Zstd (`wireId` 2 queda reservado). Sus pruebas se redactarán en el plan de 0.2.0; en este plan no existen tareas ni pruebas para ellos.

---

## 2. Decisiones ya tomadas (no reabrir)

| Tema | Decisión |
|---|---|
| Nombre | `smart-cache`. Verificado el 2026-11-23 (V-16); el mantenedor decidió mantenerlo pese a similitudes (R-14). |
| Gobierno | Repo personal en GitHub, coordenadas `io.github.<github-user>`, Apache-2.0, DCO con `Signed-off-by` verificado por DCO2 (check requerido). |
| Protección de `main` (**DM-1 revisada: opción D**) | PR obligatorio; **0 aprobaciones requeridas**; checks `ci` y `DCO` requeridos; conversaciones resueltas; sin *force-push* ni borrado; **merge por squash**; push restringido. **Sin *bypass actors*** y sin Code Owners requeridos: el mantenedor fusiona sus PR tras pasar `ci` y `DCO`; los PR externos también los fusiona el mantenedor tras revisarlos. El código del mantenedor no tiene revisión externa, y se documenta en `SECURITY.md` y `MAINTAINERS.md`. Secret scanning + push protection + Dependabot alerts + code scanning; workflows de PRs externos sin secretos y con aprobación manual. **Activa antes de la Fase 1 (G0).** Repo privado hasta completar G0. |
| Lenguaje | Kotlin con API `suspend`; fachada Java en 0.1.0; `asBlocking()` solo secundario, con advertencia de no usarlo en *event loops*. |
| Bytecode | Java 11 en núcleo y módulo Valkey; Jackson 3 puede exigir Java 17. |
| Dependencias fijas | Caffeine fijo; `slf4j-api` se mantiene; L2 solo con valkey-glide. |
| Agnosticismo | El núcleo no importa Vert.x, Ktor ni Spring (AT-M04). Ejemplos de integración: no publicados, solo compilan en CI, sin pruebas. |
| Fuente de la verdad | Una implementación del servicio del consumidor; la librería solo define el contrato del *loader* (§5.1). |
| Formatos | `Codec<V>` genérico con `formatId` (D-33). Núcleo: `ByteArrayCodec`, `StringCodec`. Módulos `smart-cache-jackson2`, `smart-cache-jackson3`. `smart-cache-gson` diferido a 0.2.0 (DM-40). |
| Comportamiento | `put` lanza si L2 falla salvo `writeFailurePolicy = FAIL_OPEN`; `invalidate` siempre lanza; `FAIL_OPEN` por defecto en lecturas; publicación no confirmada ⇒ éxito + evento `InvalidationNotConfirmed`; `l1Ttl` por defecto 30 s; cortacircuitos de L2 (DM-39). |
| Modularidad | M-1…M-8 (§4.2), cada una verificada por prueba o tarea de build. |
| Observabilidad | Eventos y stats en el núcleo; catálogo único de métricas (§8.2, normativo); módulo OpenTelemetry. Micrometer diferido a 0.2.0 (DM-40). |
| Pruebas | Solo `io.mockk`, `kotlinx.coroutines` y JUnit Jupiter. Kover aprobado. `kotlinx-coroutines-test` **aprobado** (DM-2, misma versión que `kotlinx-coroutines-core`); Spotless/ktlint y validación ABI **aprobadas** (DM-3); plugin CycloneDX para el SBOM **aprobado** (DM-42); Dokka, plugin de publicación de terceros y JMH **no adoptadas** (DM-3). |
| Seguridad de conexión | Valkey desde el archivo de configuración (DM-44), con TLS y credenciales obligatorios; sin TLS solo con `valkey.insecureForLocalDevelopment=true` en el archivo; `fromClients` para configuraciones avanzadas (DM-20). |
| CI con Valkey real | Job `contract-valkey` con el binario `valkey-server` compilado desde fuente verificada (sin Docker) y job `compression-musl` en contenedor `eclipse-temurin:21-alpine` (DM-41). |
| Publicación | Los artefactos que se publican son los que construye y atesta `release.yml`; el mantenedor los verifica, los firma con GPG en su máquina y los sube a mano (DM-42, D-41). |
| Formato L2 con Protobuf | JSON (String UTF-8 dentro de un envelope JSON) o Protobuf, ambos con kotlinx.serialization 1.11.0 en el módulo `smart-cache-kotlinx`. El formato lo fija el códec (`Codec.formatId`, D-33); en la fábrica `cache<K, V>(name, profile, format)` del módulo kotlinx, el perfil elige el códec si no se indica `format`. Motor experimental (V-22): versión fijada y confinado a ese módulo. DM-21, DM-29. |
| Compresión | LZ4 (`at.yawk.lz4:lz4-java` 1.15.0) en el módulo `smart-cache-compression`. Zstd diferido a 0.2.0 (DM-40). El núcleo no depende de compresión (M-2). DM-22. |
| Perfiles | `SIMPLE_JSON` (por defecto), `BALANCED`, `HIGH_THROUGHPUT`, `LARGE_PAYLOADS`. Un perfil fija formato, umbral, TTL y ausencias; ningún perfil activa compresión (DM-43); un valor explícito gana siempre. DM-31. |
| Caché de ausencias (guardar `null`) | Desactivada por defecto y en todos los perfiles; se activa con `negativeCacheTtl` (§5.1, §6.7.1). DM-24, DM-33. |
| Modo de invalidación | `PUBSUB` (por defecto) o `TTL_ONLY` (sin bus; L1 acotada por `l1Ttl`). DM-25. |
| Alcance | El mantenedor **confirmó el alcance de §1.2** el 2026-11-23. La revisión del 2026-11-28 lo amplía con las extensiones de §1.2 (DM-21…DM-26). La revisión del 2026-12-10 recorta Gson, Micrometer y Zstd a 0.2.0 (DM-40) y añade cortacircuitos, conexión segura, contrato real en CI y SBOM (DM-39…DM-42). |

---

## 3. Verificación de datos externos (2026-11-23)

✅ confirmado con fuente · ⚠️ parcial o sin fuente independiente · **[VERIFICAR]** pendiente. Las versiones concretas viven en `gradle/libs.versions.toml` (T-0.5); esta tabla solo da la referencia vista.

| # | Hecho | Estado | Evidencia / tarea |
|---|---|---|---|
| V-1 | valkey-glide Java: `io.valkey:valkey-glide`, última estable **2.6.0** (antes 2.5.3). El uber jar sin *classifier* incluye nativas de linux x86_64/aarch64 (+musl), osx x86_64/aarch64 y windows x86_64. | ✅ | Maven Central + listado del jar |
| V-2 | En Glide 2.6.0 `BaseClient` es una clase abstracta no final con `static {}` que invoca `NativeUtils.loadGlideLib()` y lanza `RuntimeException` si falla. Por análisis estático (`javap`), mockk sobre `BaseClient` **cargaría la nativa**. | ✅ confirmado en ejecución (V-28, G9: cargar la clase carga la nativa) | S-4 |
| V-3 | Firmas presentes en `BaseClient` 2.6.0: `set(GlideString, GlideString, SetOptions)`, `get(GlideString)`, `unlink(GlideString[])`, `publish(GlideString, GlideString)` y `(String, String)`, `subscribe(Set<String>, int)`, `getPubSubMessage()`, `tryGetPubSubMessage()`, `getPubSubMessageCount()`; `SetOptions.builder().conditionalSetOnlyIfNotExist().expiry(SetOptions.Expiry.Milliseconds(Long))`; `GlideString.of(byte[])`. | ✅ firmas · semántica y orden de argumentos **[VERIFICAR]** | S-1 |
| V-4 | `GlideClient.scan(GlideString, ScanOptions)`; `GlideClusterClient.scan(ClusterScanCursor, ScanOptions)`; `GlideClusterClient.publish(msg, channel, boolean sharded)`. | ✅ firmas · paginación/cursor **[VERIFICAR]** | S-1 |
| V-5 | (Medido en V-28, G8: un corte de `CLIENT KILL TYPE pubsub` deja ~3 s sin entregar, ~3 000 mensajes perdidos a 1 000 msg/s, sin duplicados; la re-suscripción es automática.) Pub/sub de Glide: suscripción dinámica desde 2.3; *polling* y *callback* **no se mezclan**; cola de *polling* sin límite; reconciliación periódica (3 s) y re-suscripción automática; la documentación admite **posible pérdida de mensajes**. | ✅ documentación; pérdida real medida en V-28 G8 (~3 s, ~3 000 mensajes a 1 000 msg/s) | S-2 (a) confirma en cluster |
| V-6 | Glide tiene *client-side caching* propio (solo GET/MGET/HGETALL/SMEMBERS; guarda respuestas crudas). No se usa (D-6). | ✅ | — |
| V-7 | Versiones estables vistas: Kotlin 2.4.21, kotlinx-coroutines 1.11.0, Caffeine 3.3.1, mockk 1.14.12, JUnit Jupiter 5.14.4 y 6.1.3, Jackson 2.x 2.23.0 (LTS 2.21.x), Jackson 3 3.3.0 (LTS 3.1.x), Gson 2.15.0, opentelemetry-api 1.68.0, micrometer-observation 1.18.0, slf4j-api 2.0.20, Kover 0.9.11. | ✅ | T-0.5 las fija |
| V-8 | JUnit Jupiter 6.x exige Java 17 en ejecución; 5.14.x corre en Java 8+. | ⚠️ conocimiento previo **[VERIFICAR]** | ADR-004 (T-0.4) |
| V-9 | Jackson 3: paquete `tools.jackson`, exige Java 17. Jackson 2.x corre en Java 8. | ⚠️ dato aportado por el mantenedor | — |
| V-10 | La API de **métricas** de OpenTelemetry Java es estable (instrumentos síncronos y observables en `opentelemetry-api`). | ✅ | — |
| V-11 | Las *keyspace notifications* de Valkey están desactivadas por defecto, se basan en pub/sub (*fire-and-forget*) y en cluster son locales al nodo. | ⚠️ fuentes secundarias | D-12 |
| V-12 | Los rulesets están disponibles en repos públicos gratuitos; cada opción concreta (bypass, Code Owners, restricción de push) no se confirmó. | ⚠️ **[VERIFICAR]** | T-0.2 |
| V-13 | DCO2 (`cncf/dco2`) reemplaza a `dcoapp/app`, está marcado beta; su comportamiento con correos `noreply` no está documentado. | ⚠️ **[VERIFICAR]** | T-0.2, ADR-006 |
| V-14 | Maven Central (Central Portal): namespace `io.github.<github-user>` verificable automáticamente; firma PGP `.asc`, *sources jar*, *javadoc jar*, POM completo y checksums por artefacto. | ⚠️ **[VERIFICAR]** lista actual de campos | T-11.1 |
| V-15 | "Valkey" es marca de LF Projects, LLC; su política recomienda usarla como adjetivo y no como parte del nombre de producto. No se encontró regla específica para uso nominativo de terceros. | ⚠️ **[VERIFICAR]** | DM-10, ADR-014 |
| V-16 | Nombre: Maven Central tiene `org.smart4j:smart-cache` (2014, abandonado); GitHub tiene `redis-field-engineering/redis-smart-cache` y `fikisipi/SmartCache`. Con `io.github.<github-user>` no hay colisión de coordenadas. | ✅ | R-14 |
| V-17 | Estabilidad y baseline de Java de `micrometer-observation` 1.x. | Diferido a 0.2.0 (DM-40) | — |
| V-18 | `kotlinx-coroutines-test` pertenece al repo kotlinx.coroutines pero es otro artefacto. | aprobado por el mantenedor | DM-2 |
| V-19 | `maven-publish` de Gradle **no** exporta dependencias `compileOnly` al POM. | ✅ conocimiento de la herramienta; **[VERIFICAR]** en T-11.1 (positivo de AT-M10 con `maven-publish`) | D-24 |
| V-20 | (Superado por DM-21; no se usa en 0.1.0.) protobuf-java: última estable **4.36.2**. La última publicada en Maven (4.37.0-RC3) es candidata, no se usa. Las clases raíz de `protobuf-java-4.36.2.jar` están en bytecode **52** (Java 8); no tiene `META-INF/versions`. | ✅ medido (`javap` sobre el jar de Maven Central, 2026-11-28). El JDK mínimo no aparece por artefacto en la documentación de Google; solo la política general "Java ≥ 8". | §5.4, DM-21 |
| V-21 | zstd-jni: última **1.6.0-1**. Clases raíz en bytecode **52** (Java 8); `module-info` en 53, que el classpath ignora; clases FFM en `META-INF/versions/22`. Binarios nativos: `darwin/aarch64`, `darwin/x86_64`, `linux/amd64`, `linux/aarch64`, `linux/arm`, `linux/i386`, `linux/loongarch64`, `linux/mips64`, `linux/ppc64`, `linux/ppc64le`, `linux/riscv64`, `linux/s390x`, `win/amd64`, `win/aarch64`, `win/x86`, `aix/ppc64`, `freebsd/amd64`, `freebsd/i386`. Sin build musl declarado. | ✅ medido en el jar. Round-trip de 256 KiB verificado en macOS arm64 con JDK 21 (2026-11-28). **Alpine arm64 probado (V-29): carga y round-trip OK; amd64 no probado.** | DM-22, R-34 |
| V-22 | `kotlinx.serialization` ProtoBuf está marcado `@ExperimentalSerializationApi`. Según la documentación oficial, todos los formatos salvo JSON son experimentales y pueden cambiar en cualquier versión; no hay compromiso de estabilidad publicado. | ✅ fuente oficial: [kotlinx.serialization, docs/formats.md](https://github.com/Kotlin/kotlinx.serialization/blob/master/docs/formats.md) y [ExperimentalSerializationApi](https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-core/kotlinx.serialization/-experimental-serialization-api/). | DM-21, R-35 |
| V-23 | lz4-java `at.yawk.lz4:lz4-java` 1.15.0 (última estable): clases raíz en bytecode **51** (Java 7); `META-INF/versions/9`; nativas en `net/jpountz/util/` para `darwin` (x86_64, aarch64), `linux` (amd64, aarch64, i386, ppc64le, riscv64, s390x) y `windows/amd64`. Es un fork mantenido por terceros: **riesgo de gobierno** (R-33). | ✅ medido en el jar; **fallback Java puro ✅ medido en V-29** (cae a `LZ4JavaSafe`; método exacto en ADR-020, S-5) | DM-22 |
| V-24 | aircompressor: última release **3.16**, artefacto `io.airlift:aircompressor-v3`. El `pom` del tag 3.16 fija `targetJdk` **25** y el README exige **Java 22+** con `sun.misc.Unsafe`. **Descartada** para un núcleo Java 11. | ✅ fuente (`pom.xml` del tag 3.16 y README) | DM-22 |
| V-25 | Caffeine 3.x requiere Java 11 o superior; la 3.0.0 elevó la base desde Java 8 y Java 8 se queda en la 2.x. Confirma la base Java 11 de §4.2. | ✅ notas de release y trackers de Infinispan y Camel; fuente secundaria | §4.2 (bytecode) |
| V-26 | kotlinx.serialization **1.11.0** (JSON y ProtoBuf), medido con `java` sin compilador Kotlin sobre los jars de Maven Central (2026-11-28). **OK**: `String`, `Int`, `List`, `Set`, `Map` con cualquier clave, anidados, lista vacía, `Map<String, String?>` con `null` (solo codificación). **Falla en ProtoBuf**: `null` raíz y `null` dentro de una lista (`'null' is not supported as the value of a list element in ProtoBuf`). JSON acepta ambos. **Verificado con el plugin de Kotlin 2.3.20 (revisión adversaria, 2026-11-28; salida en el scratchpad `adversarial`)**: propiedades nulables y `Map<String, String?>` con `null` hacen ida y vuelta; un campo nuevo con default es compatible en ambos sentidos; un campo nuevo sin default en un mensaje antiguo da `MissingFieldException`; el wire de ProtoBuf es byte a byte igual a la codificación manual de la especificación protobuf para enteros negativos y cadenas (no probado: campos repetidos empaquetados, proto2 ni otros lenguajes). `sealed` en ProtoBuf funciona sin módulo y escribe el nombre simple de la clase; `sealed` en JSON escribe `"type"`. JSON acepta `null` dentro de listas y claves duplicadas (gana la última, en silencio). **Corrupción silenciosa en ProtoBuf**: una lista o un mapa nulable vacío se lee como `null`; una cadena con surrogate suelto (`\uD800`) se escribe como `?`. `@ExperimentalSerializationApi` es `WARNING`, no error: con `-Werror` el build falla sin `@OptIn`. | ✅ medido; la documentación oficial no responde a estos casos | DM-21, DM-27, AT-TY01…TY04 |
| V-27 | Polimorfismo `sealed` con `@SerialName` en cada subclase: renombrar la clase Kotlin conserva la decodificación de datos antiguos, en ProtoBuf y en JSON (verificado con kotlinx 1.11.0, 2026-11-28; el nombre de serie es el valor de `@SerialName`). Sin `@SerialName`, el nombre de serie es el nombre de la clase: renombrarla rompe la decodificación (`SerializationException`). | ✅ medido en scratchpad `adversarial/poly` | DM-32, AT-TY05, AT-TY08 |
| V-28 | **GLIDE 2.6.0 contra Valkey 9.2.1 real** (standalone y cluster de 3 primarios, 2026-11-28; reproductores en el scratchpad `glide`). **G1** `SET NX PX` devuelve `OK` la primera vez y `null` la segunda; TTL en milisegundos. **G2** `GlideString` es binario exacto (0x00, 0xFF, 1 MiB). **G3** `unlink` multi-clave en cluster **se reparte por slot en el cliente** (3 claves en slots distintos: `Long(3)`, todas borradas); el servidor sí rechaza `UNLINK` multi-slot directo (`CROSSSLOT`, verificado con `valkey-cli`). **G4** la API tipada `publish` recibe **(mensaje, canal)**: `publish(X, M)` entrega el mensaje `X` al canal `M` (verificado). **G5** scan de cluster completo: 2 000 claves, 0 duplicados, 0 perdidas. **G6** `tryGetPubSubMessage` no bloquea (2–15 µs); `getPubSubMessage` bloquea; orden por publicador **solo si cada publicación se espera** (las asíncronas en lote se reordenan y chocan con el límite de peticiones en vuelo). **G7** `Thread.interrupt` sobre `getPubSubMessage` lanza `InterruptedException` pero deja un `Future` huérfano que consume el siguiente mensaje; `close()` no libera a un llamador bloqueado. **G8** `CLIENT KILL TYPE pubsub`: re-suscripción automática, sin duplicados, pero ~3 s sin entregar (~3 000 mensajes perdidos a 1 000 msg/s). **G9** cargar la clase carga la nativa (376 ms en frío). **G10** `subscribe(Set<String>, int)` dinámico funciona. **G11** conexión a puerto cerrado: `ExecutionException` con `ClosingException`, tras ~2,4 s. | ✅ medido; G1–G10 reproducidos por el auditor adversario (G4, G7 y G3 también reproducidos por nosotros) | DM-34, DM-35, DM-38, S-1, S-2, S-4 |
| V-29 | **Compresión por plataforma** (2026-11-28, reproductores en el scratchpad `compress`). macOS arm64, Linux amd64 y Linux arm64 (glibc, JDK 21): zstd-jni y lz4-java cargan nativas y hacen round-trip. **Alpine arm64 (musl)**: zstd-jni **carga y hace round-trip** (el `.so` glibc se acepta en esa prueba; amd64 no probado); lz4-java **cae en silencio** a `LZ4JavaSafe` (`UnsatisfiedLinkError` interno). Sin nativa en el jar, zstd lanza `UnsatisfiedLinkError` y no hay camino Java. `LZ4Factory.fastestInstance()` cae a Java, sin propiedad para forzarlo. Zstd sin tamaño de salida usa un tope global de 512 MiB; LZ4 seguro exige el tamaño original. | ✅ medido por el auditor adversario, reproducido en macOS | DM-22, R-34, R-50, S-5, S-6 |
| V-30 | Los canales de pub/sub de Valkey **no** dependen de la base lógica: un publish en la base 10 llega a un suscriptor en la base 1. `SELECT` no aísla canales; el aislamiento lo dan `keyPrefix` distinto y las ACL. | ✅ [Valkey Pub/Sub](https://valkey.io/topics/pubsub/) (ejemplo oficial de publish en db 10 con suscriptor en db 1). Lo que queda por confirmar en vivo es el comportamiento en cluster con `cluster-databases` (S-2 (c)). | D-39, §7.4, S-2 |
| V-31 | GLIDE Java: TLS con `GlideClientConfiguration.builder().useTLS(true)`; credenciales con `.credentials(ServerCredentials.builder()...)`. La rotación con `updateConnectionPassword(newPassword, immediateAuth)` cambia la contraseña **solo en el cliente**: no altera el servidor, que requiere una operación ACL aparte. Las páginas muestran dos APIs distintas (paquete `glide.api` con dos argumentos y `com.valkey.glide` con uno): hay que fijar la versión exacta antes de escribir código. | ⚠️ parcial: [Java Wrapper (wiki)](https://github.com/valkey-io/valkey-glide/wiki/Java-Wrapper), [Configure TLS](https://glide.valkey.io/how-to/security/tls/), [Configure Dynamic Password](https://glide.valkey.io/how-to/security/dynamic-authentication/). Confirmar con `javap` sobre el jar fijado en S-1. | S-1, T-6.4, DM-20 |
| V-32 | Replicación asíncrona: un failover inesperado puede perder escrituras confirmadas por el primario anterior. `WAIT` reduce la probabilidad sin eliminarla y devuelve el número de réplicas alcanzadas, que el cliente debe comprobar. Un failover **coordinado** (planificado) no pierde escrituras confirmadas. | ✅ [Valkey Replication](https://valkey.io/topics/replication/), [WAIT](https://valkey.io/commands/wait/), [Cluster tutorial](https://valkey.io/topics/cluster-tutorial/). La pérdida real en cluster la mide S-2 (a). | G1 (c), R-54 |

---

## 4. Arquitectura

### 4.1 Módulos
```
smart-cache-bom            java-platform con las versiones de todos los módulos publicados            M-6
smart-cache-core           api · spi · internal · fachada Java · códecs base · catálogo de métricas
smart-cache-valkey         ValkeyL2Store, ValkeyInvalidationBus, ValkeyConnection (único con Glide)    M-1, M-7
smart-cache-jackson2       Jackson2Codecs (único con com.fasterxml.jackson)
smart-cache-jackson3       Jackson3Codecs (único con tools.jackson; Java 17)
smart-cache-kotlinx        KotlinxJsonCodec, KotlinxProtobufCodec, cache<K,V>() (únicos con kotlinx.serialization)                            M-1
smart-cache-compression    Lz4 (único con at.yawk.lz4)                                                M-1
smart-cache-opentelemetry  métricas con instrumentos observables + spans opcionales; solo opentelemetry-api
smart-cache-testkit        InMemoryL2Store, InMemoryBusHub, Faulty*, relojes de prueba que implementan los relojes de core con tipos de la stdlib (publicado, experimental; sin cobertura exigida; sin tipos de kotlinx en su API)
examples/                  integraciones por framework; solo compilan en CI (no publicado)
spikes/                    proyecto Gradle independiente, NO incluido en settings.gradle.kts
```
**Nombres de proyecto Gradle**: `:smart-cache-core`, `:smart-cache-valkey`, `:smart-cache-jackson2`, `:smart-cache-jackson3`, `:smart-cache-kotlinx`, `:smart-cache-compression`, `:smart-cache-opentelemetry`, `:smart-cache-testkit` y `:smart-cache-bom` (8 módulos publicados más el BOM); `build-logic` entra por `includeBuild`. En ACCEPTANCE-TESTS, «core», «valkey», «jackson2»… son los nombres lógicos de esos proyectos. `spikes/` es un build independiente (S-0) que consume los `testFixtures` de core por `includeBuild`.

Paquete raíz `io.github.edgar2701.smartcache` (`BASE_PKG`, decidido por el mantenedor el 2026-12-15), definido **una sola vez** en `gradle.properties` (`smartcache.group`). El paquete base es el grupo con los guiones sustituidos por guiones bajos (`smartcache.basePackage`). Subpaquetes: `api`, `spi` (`@ExperimentalSmartCacheSpi` hasta 1.0), `internal` (todo lo interno que deba verse desde otros módulos y pruebas lleva `@InternalSmartCacheApi`, que exige opt-in: la anotación es `@RequiresOptIn(level = ERROR)`).

### 4.2 Reglas de modularidad (cada una = prueba o tarea de build que falla)
| Regla | Enunciado | Verificación (dueña) |
|---|---|---|
| M-1 | Cada librería **de integración** de terceros vive en un solo módulo: `io.valkey`→valkey; `com.fasterxml.jackson`→jackson2; `tools.jackson`→jackson3; `io.opentelemetry`→opentelemetry; `com.github.ben-manes.caffeine`→core; `at.yawk.lz4`→compression. Grupos compartidos permitidos en cualquier módulo: `org.jetbrains` (annotations, de M-2), `org.jetbrains.kotlin`, `org.slf4j` y `org.jetbrains.kotlinx:kotlinx-coroutines-*`. `org.jetbrains.kotlinx:kotlinx-serialization-*` pertenece a `smart-cache-kotlinx` (tabla `THIRD_PARTY_OWNER_BY_GROUP` por artefacto, no por grupo). Excepción: `com.fasterxml.jackson.core:jackson-annotations` en jackson3 (grupo distinto en Jackson 3; medida en el POM de `jackson-databind` 3.1.9, ADR-007). Tabla en la constante `THIRD_PARTY_OWNER_BY_GROUP` (los artefactos JVM llevan sufijo `-jvm` y se comparan por grupo). | AT-M02 (T-0.8a) |
| M-2 | Dependencias de runtime del núcleo: lista cerrada `kotlin-stdlib`, `kotlinx-coroutines-core`, `caffeine`, `slf4j-api` + transitivas, listadas en ADR-007 antes de cerrar T-0.8a y fijadas en `ALLOWED_CORE_TRANSITIVE_COORDINATES`: `kotlin-stdlib`, `kotlinx-coroutines-core-jvm`, `caffeine`, `slf4j-api`, `org.jetbrains:annotations` más las transitivas de Caffeine 3.3.1 (`org.jspecify:jspecify`, `com.google.errorprone:error_prone_annotations`), medidas en sus POM (ADR-007). Agregar otra exige ADR aprobado. | AT-M01 (T-0.8a) |
| M-3 | Los módulos `smart-cache-jackson2`, `smart-cache-jackson3` y `smart-cache-opentelemetry` declaran su librería como `compileOnly` **y** el POM publicado la declara con `<scope>provided</scope>` y la **versión mínima soportada** (D-24); el consumidor aporta su versión dentro del rango documentado. `smart-cache-valkey` declara Glide como `api` (su API pública expone `BaseClient`). `smart-cache-kotlinx` declara `kotlinx-serialization-json` y `kotlinx-serialization-protobuf` como `api` (su API expone `KSerializer`, `Json` y `ProtoBuf`). `smart-cache-compression` declara sus librerías como `implementation` (ningún tipo de terceros en su API). Verificación: AT-M10 (los tres primeros) y AT-M12 (ámbito de las dependencias de valkey, kotlinx y compression). | AT-M10 (T-0.8b, solo NEG; positivo en T-11.1); AT-M12 (T-0.8b, solo NEG; positivo al declarar las dependencias); `testWithMinimumVersion`/`testWithLatest` (T-8.1, T-8.2, T-9.2) |
| M-4 | Ningún tipo de terceros en la API pública (ni `Flow`, `CoroutineDispatcher`, `Job`, tipos de Caffeine o slf4j); permitidos `kotlin.*`, `java.*` y propios. **Excepciones (DM-16, lista cerrada `M4_ALLOWED_EXTERNAL_TYPES_BY_MODULE`)**: valkey → `glide.api.BaseClient`; jackson2 → `com.fasterxml.jackson.databind.ObjectMapper`; jackson3 → `tools.jackson.databind.json.JsonMapper` **[VERIFICAR]**; kotlinx → `kotlinx.serialization.KSerializer`, `kotlinx.serialization.json.Json`, `kotlinx.serialization.protobuf.ProtoBuf`; compression → ninguno; opentelemetry → `io.opentelemetry.api.OpenTelemetry`. Cualquier otro tipo externo en la API de un módulo falla la prueba. Se excluyen `..internal..` y elementos con `@InternalSmartCacheApi`. | AT-M03 (T-0.8a; se ejecuta sobre cada módulo al añadirlo) |
| M-5 | Sin *shading* ni *uber jars* propios: cada JAR contiene solo clases bajo `BASE_PKG` y `META-INF`. | AT-M05 (T-0.8a) |
| M-6 | BOM `smart-cache-bom` con todos los módulos publicados. | AT-M06 (T-0.6) |
| M-7 | Módulo Valkey opcional: el `runtimeClasspath` del núcleo no contiene `io.valkey` y sus `.class` no referencian `glide/`. | AT-M07 (T-0.8a) |
| M-8 | El núcleo no importa `kotlinx.serialization` ni `com.google.protobuf`; los formatos viven solo en `smart-cache-kotlinx`. | AT-M11 (T-0.8a; NEG) |
| M-9 | Toda dependencia de terceros que no esté en M-2 vive en un módulo opcional o de integración (M-1). Las dependencias van de los módulos opcionales hacia el núcleo, nunca al revés: el núcleo compila y sus pruebas pasan sin ningún módulo opcional. Quien usa la librería aporta lo que necesita su módulo, y una dependencia insegura se retira sin tocar el núcleo. La regla de `wireId` 1 (solo `OfficialCompressor`, DM-22) no cambia con M-9: pendiente de decisión del mantenedor. | AT-M16 (T-0.8a; NEG) |
| Presupuesto de JAR | JAR del núcleo ≤ `CORE_JAR_MAX_BYTES` (= tamaño medido × `JAR_BUDGET_MARGIN`; se fija en T-9.5 con el código completo). | AT-M08 (mecanismo T-0.8b; valor T-9.5) |
| Bytecode | Java 11 (`CLASS_FILE_MAJOR_JAVA_11` = 55) en todos salvo jackson3 (`CLASS_FILE_MAJOR_JAVA_17` = 61). Kotlin: `jvmTarget` + `-Xjdk-release`. | AT-M09 (T-0.6) |
| Advertencia | El README avisa de que `kotlin-stdlib` es un piso inevitable. | AT-OS04 (T-10.1) |

### 4.3 Decisiones de diseño (cada una con ≥ 2 alternativas reales)
| ID | Decisión | Alternativas evaluadas y motivo del descarte |
|---|---|---|
| D-1 | API `suspend` con fachada Java `CompletionStage` en el mismo módulo; builders con `java.time.Duration`; extensiones Kotlin con `kotlin.time.Duration`. | (a) Java-first con futures: poco idiomática en Kotlin. (b) Solo `suspend`: Java tendría que usar `runBlocking`. (c) Módulo Java separado: más superficie sin beneficio. (d) `kotlin.time.Duration` en la API pública: es *value class*, inutilizable desde Java. |
| D-2 | Clave `KeyCodec<K>`→`String`; valor `Codec<V>`↔`ByteArray`. | (a) Serialización implícita: oculta el formato y abre riesgo de seguridad. (b) Claves `ByteArray`: no inspeccionables con `valkey-cli`. |
| D-3 | Núcleo sin Valkey; SPI `L2Store`/`InvalidationBus` (sin tipos de coroutines). | (a) Núcleo acoplado a Glide: no testeable sin red, viola M-7. (b) SPI con `Flow`: filtra un tipo de terceros (M-4). (c) SPI con `CompletionStage`: pierde cancelación estructurada y complica el núcleo. |
| D-4 | `SmartCacheManager` por conexión; muchas cachés sobre **un** canal y **un** espacio de secuencias. | (a) Un canal por caché: N suscripciones y N detectores. (b) Manager global estático: estado oculto y mala testabilidad. |
| D-5 | `put` = evict local → `SET` en L2 → evict local → publicar → evict local de nuevo dentro de `NonCancellable` (no poblar L1). El primer evict impide que una carga concurrente repueble L1 con el valor viejo mientras el `SET` está en curso; el último cubre la carga que termine durante el `SET` o la publicación. | (a) Poblar L1 en `put`: carrera con un segundo escritor. (b) Publicar antes de evictar localmente: el escritor sirve su valor viejo hasta 2 s y cancelar salta la evicción. (c) Escribir-a-través con versión comparada: exige versión por clave, fuera de alcance. |
| D-6 | Protocolo (secuencias, heartbeat, huecos) en el núcleo sobre un transporte "tonto"; invalidación por pub/sub propio. | (a) Lógica en el módulo Valkey: imposible de probar sin Valkey. (b) `CLIENT TRACKING` (client-side caching de Glide con `serverAssisted`): solo cubre GET/MGET/HGETALL/SMEMBERS, guarda respuestas crudas (no objetos decodificados) y no da control sobre la detección de pérdida. (c) Confiar en que el canal no pierde mensajes: la documentación admite pérdida (V-5). |
| D-7 | Suscriptor en modo *polling* con suscripción dinámica (Glide ≥ 2.3 **[VERIFICAR mínima en S-2]**); cliente suscriptor dedicado. | (a) *Callback*: exige crear nosotros el cliente con la configuración de pub/sub. (b) Mezclar *polling* y *callback*: prohibido por Glide. (c) Mismo cliente para comandos y suscripción: Glide lo permite pero recomienda no hacerlo con alto volumen. |
| D-8 | Frontera con Glide: interfaz propia `ValkeyCommands`; adaptador `GlideValkeyCommands` y fábrica en el paquete `...valkey.glide` (≤ `GLIDE_BOUNDARY_MAX_LINES`, sin lógica, excluido de Kover). `FakeValkeyCommands` es un mapa y una cola en memoria que implementa **nuestro puerto** (no emula el protocolo). | (a) mockk sobre `BaseClient`: carga la nativa en `static {}` (V-2). (b) mockk sobre `GlideClient`: mismo problema. (c) Emular el servidor Valkey en proceso: reimplementa el protocolo y valida poco. La semántica real de Valkey se valida manualmente (S-1, S-2, T-6.5). |
| D-9 | Sobre de valor versionado con `expiresAtEpochMillis` y *flags* reservados (§7.2). | (a) `PTTL` extra por lectura: doble *round-trip*. (b) Sin expiración lógica: L1 podría sobrevivir a L2 hasta `l1Ttl`. |
| D-10 | `schemaVersion` en el prefijo de clave de L2 + propagación de invalidación entre versiones (INV-I9). | (a) Sin versión: DTOs distintos se pisan en despliegues graduales. (b) Versionar vía `cacheName`: el consumidor cambia el nombre y pierde la invalidación entre versiones. (c) Versión solo en el valor: la versión antigua falla al deserializar. |
| D-11 | *Single-flight* propio (mapa + *scope* con `SupervisorJob`). La carga compartida corre en el *dispatcher* del *scope* de la caché (`Dispatchers.Default`, inyectable con `@InternalSmartCacheApi`) y **no hereda** elementos de contexto del primer llamador. | (a) `AsyncCache` de Caffeine: el flujo L2→fuente necesita *tickets* de invalidación y que `null` no se cachee, que no encajan en su `compute`. (b) Sin single-flight: *stampede* local. |
| D-12 | "Vence" = `expiresAt` del sobre (TTL de L1 ≤ remanente de L2). | (a) *Keyspace notifications*: desactivadas por defecto, locales al nodo, se pierden al desconectar (V-11). (b) Publicar un evento al vencer: Valkey no lo hace. |
| D-13 | Telemetría: el núcleo emite `CacheEvent`/`CacheStats`; los módulos traducen. | (a) Micrometer/OTel en el núcleo: viola M-2. (b) Solo logs: no son métricas. |
| D-14 | Flujo rojo→verde con `@Tag("RED")` + `testRed` + `verifyRedIsRed`; nivel B con *fixture negativo*. | (a) `@Disabled`: oculta pruebas sin demostrar rojo. (b) `main` en rojo: imposible con CI requerido. (c) Pruebas rojas solo dentro de cada tarea: pierde la especificación previa que pidió el mantenedor. |
| D-15 | Semántica de fallo (§6.4): `put`/`invalidate` lanzan; lecturas `FAIL_OPEN`; publicación no confirmada = éxito + evento. | (a) Todo `FAIL_OPEN`: un `invalidate` fallido deja dato viejo en L2 sin que el llamador lo sepa. (b) Todo lanza: una caída del bus tumbaría las escrituras de negocio. |
| D-16 | Tracker de invalidaciones por *stripes* (`TRACKER_STRIPE_COUNT`). | (a) Contador global: cada invalidación impide poblar L1 en toda la caché. (b) Versión por clave: memoria proporcional a las claves. |
| D-17 | Cargas escriben con `IF_ABSENT` (o `ALWAYS` solo para sobres corruptos o vencidos). | (a) `ALWAYS`: una carga lenta pisa un `put` concurrente. (b) Lápida en L2 tras `invalidate`: cierra la carrera cache-aside pero añade un invariante, un flag y coste de lectura; se deja para después de 0.1.0 (DM-19). (c) CAS con versión: exige versión por clave. |
| D-18 | *Heartbeat* emitido por cada instancia por el mismo canal. | (a) Líder que emite: elección y SPOF. (b) Canal aparte: otra suscripción sin ganar fiabilidad. |
| D-19 | Un hueco de secuencia ⇒ vaciar L1 y anular *tickets* **sin** `DEGRADED`; `DEGRADED` por silencio o por `gapEpisodesBeforeDegrading` **episodios** de hueco dentro de `gapWindow` (tormenta de huecos), con histéresis (`RECOVERY_CONSECUTIVE_HEARTBEATS`). Un **episodio** agrupa todos los huecos (de cualquier origen) detectados dentro de `gapEpisodeWindow` = `heartbeatInterval` × (1 + `HEARTBEAT_JITTER_RATIO`) desde el primer hueco del episodio: un solo corte del suscriptor pierde mensajes de muchos orígenes a la vez y debe contar como **un** episodio, no como N huecos (V-28 G8). Justificación: un hueco solo se detecta cuando el canal ya entrega de nuevo y L2 ya refleja el mensaje perdido (INV-I2); vaciar L1 y anular *tickets* elimina las entradas afectadas, incluidas las de otros orígenes aún no detectados. | (a) Degradar ante cualquier hueco: un solo `PUBLISH` fallido apaga L1 en toda la flota unos 10–12 s y provoca una oleada de lecturas a L2. (b) Vaciar L1 sin ningún criterio de degradación por huecos: no protege si S-2 mostrara pérdidas selectivas con la conexión viva. (c) Degradar solo ante silencio: no detecta pérdidas repetidas con heartbeats intermitentes. (d) Contar huecos por origen: una flota de ≥ 3 instancias degrada en cada reconexión del suscriptor. `gapEpisodesBeforeDegrading` = 1 reproduce (a). |
| D-20 | `invalidateAll` por `SCAN` + `UNLINK`, operación administrativa O(keyspace). | (a) Contador de generación en la clave (O(1), pero cada lectura lee el contador y deja claves huérfanas). (b) Conjunto rastreado de claves: memoria y escrituras extra. |
| D-21 | Mensaje de bus en texto con campos por `\t` y claves en base64url. | (a) Binario: más compacto, pero ilegible en `valkey-cli` y más difícil de versionar. (b) JSON: obliga a una dependencia o a un parser propio. |
| D-22 | L1 indexada por la clave **codificada** (`String`). | (a) Indexar por `K`: el receptor del mensaje no puede reconstruir `K`. (b) Mantener un mapa `String`→`K`: memoria extra. |
| D-23 | `UNLINK` en vez de `DEL`. | (a) `DEL`: bloquea el hilo del servidor con valores grandes. |
| D-24 | M-3: `compileOnly` + inyección de `<scope>provided</scope>` y versión mínima en el POM (`pom.withXml`). | (a) Dependencia ausente del POM y rango solo en README: los escáneres de dependencias no ven el rango. (b) Dependencia `runtime` normal: arrastra la librería al consumidor. |
| D-25 | Tiempo virtual con `kotlinx-coroutines-test` (DM-2 aprobada). | (a) Puerto propio `Scheduler` + `ManualScheduler`: duplica lo que ya ofrece `runTest` y añade una abstracción en todo plazo del núcleo. (b) Pruebas con tiempo real: lentas e inestables. |
| D-26 | Formatos JSON y Protobuf con kotlinx.serialization en módulo propio `smart-cache-kotlinx` (DM-21). | (a) `protobuf-java` con código generado: estable e interoperable, pero exige `.proto` y codegen en cada consumidor y no encaja con DTOs `@Serializable`. Se revisó tras la decisión del mantenedor (DM-21). (b) Protobuf en el núcleo: viola M-2 y obliga a toda la flota a esa dependencia. (c) Generar código desde `.proto` dentro de la librería: la librería no conoce el esquema del consumidor. |
| D-27 | Compresión dentro del sobre (flags y `compressorWireId`), aplicada después del códec y antes de L2. Compresores como interfaz del núcleo; librerías en módulo propio (DM-22). | (a) Compresión dentro de cada `Codec`: duplica la lógica por formato y no permite un umbral común ni la marca `ABSENT`. (b) Compresión en el núcleo: viola M-2. (c) Decorador de `Codec` con la marca dentro del payload: no hay un sitio común para el umbral ni para la protección contra descompresión excesiva. |
| D-28 | Caché de ausencias con sobre `ABSENT` y TTL corto (`negativeCacheTtl`, §6.7.1, DM-24). | (a) Lápida en L2 tras invalidar (D-17 b): cierra la carrera, pero añade un invariante y un coste de lectura; sigue diferida. (b) Solo L1: no protege L2 ni a otras instancias. (c) Sin caché de ausencias (estado anterior): la presión sobre la fuente en *cache penetration* no tiene mitigación. |
| D-29 | Perfiles como valores que rellenan `CacheConfig` sin reemplazar sus defaults; un valor explícito siempre gana (DM-31). | (a) Subclases de configuración por perfil: más superficie de API sin beneficio. (b) Cambiar los defaults de §6.6 a `BALANCED`: exige ADR (DM-11) y pondría una compresión en el camino por defecto. (c) Que el perfil elija el códec dentro del núcleo: el códec depende del DTO, no de la carga. En el módulo kotlinx, la fábrica `cache<K, V>` sí usa la fila «Formato» del perfil para elegir el códec (§5.4, §5.6). |
| D-30 | Modo `TTL_ONLY` que no crea bus ni coordinador; `PUBSUB` es el modo por defecto (DM-25). `TTL_ONLY` solo se activa con la confirmación del archivo (DM-44); la fábrica `ttlOnlyCacheManager` queda interna; no hay sobrecarga sin bus que lo active en silencio (D-40). | (a) Bus "nulo" dentro del modo normal: el silencio del heartbeat degradaría L1 (D-19) en vez de usar solo `l1Ttl`. (b) Desactivar el heartbeat solo por configuración: el coordinador sigue activo con sus degradaciones. (c) No ofrecer el modo: el caso "solo TTL" queda sin soporte. |
| D-31 | Envelope JSON legible con forma fija `{"f":1,"e":…,"v":…}` cuando el códec declara `formatId = WireFormats.JSON` y no hay compresión; binario en otro caso; detección por primer byte (DM-29). Las ausencias usan siempre el sobre binario: el sobre JSON no tiene variante de ausencia. | (a) JSON crudo: sin ausencias ni metadatos; el TTL requiere `PTTL`. (b) Envelope binario siempre: no legible en valkey-cli. (c) Envelope JSON siempre: obliga a envolver también los valores comprimidos, que ya no son texto. |
| D-32 | Un valor que el formato no puede representar falla al escribir (`UNSUPPORTED_SHAPE`); no se cambia de formato automáticamente (DM-27). | (a) Cambiar de formato por valor: mezcla formatos dentro de una caché y complica lecturas y despliegues. (b) Guardar un valor parcial (p. ej. sin los `null` de la lista): pierde datos sin aviso. |
| D-33 | El formato en L2 lo declara el propio códec: `Codec<V>.formatId` (0 opaco, 1 JSON, 2 Protobuf, 3..255 propios). No existe un ajuste `format` en `CacheConfig` ni un tipo `CacheSerializer`. | (a) Ajuste `format` en la configuración además del códec: dos fuentes de verdad que pueden contradecirse (p. ej. `StringCodec` con formato JSON). (b) Inferir el formato inspeccionando los bytes: frágil. |
| D-34 | La clave de L2 y los mensajes usan la **versión efectiva de esquema** `effectiveSchemaVersion` = `schemaVersion` + `~f` + `formatId` + `c` + `compressorWireId` configurado (0 si no hay compresor). Cambiar de códec, formato o compresor equivale a cambiar de versión: las claves no se mezclan y la invalidación entre versiones (INV-I9) cubre el despliegue gradual. | (a) Sin sufijo: un despliegue que cambia de perfil hace que las instancias antiguas vean `Unsupported` y llamen al *loader* en cada lectura sin poblar L1. (b) Exigir al consumidor que suba `schemaVersion` a mano: se olvida. |
| D-35 | Cortacircuitos de L2 en el núcleo, uno por manager, sobre todas las operaciones de `L2Store` (§6.8, DM-39). | (a) Sin cortacircuitos: con Valkey caído cada petición espera `l2RequestTimeout` (R-25). (b) Cortacircuitos en el adaptador Valkey: no protege otros `L2Store` y duplica lógica. (c) Por caché: el fallo de L2 es de la conexión, no de la caché. |
| D-36 | Las causas de terceros se **sanean**: `SmartCacheException.cause` es un `ThirdPartyFailure` cuyo mensaje es solo el nombre cualificado de la clase original y que conserva su *stack trace*. Nunca se encadena la excepción original (sus mensajes pueden contener valores, p. ej. Jackson). | (a) Encadenar la original: fuga de datos (AT-S07). (b) Sin causa: se pierde el diagnóstico. |
| D-37 | El coordinador rechaza mensajes que **no** pueden ser legítimos: `sentAtEpochMillis` fuera de `MESSAGE_MAX_AGE_MILLIS`, salto de `sequence` mayor que `MAX_SEQUENCE_JUMP`, o mensaje con el `originId` propio que este manager no emitió. Cada rechazo es visible (`MessageIgnored` con motivo y métrica). No hay firma (§1.3, §7.4). | (a) HMAC en 0.1.0: exige gestión y rotación de claves (DM-36). (b) Sin comprobaciones: una `sequence` falsificada suprime en silencio invalidaciones legítimas y un falso mensaje propio oculta el silencio del canal. |
| D-38 | L1 guarda `L1Entry(value, weight)`: el peso se calcula **al poblar**, en el núcleo, con `Weigher<K, V>` sobre la clave y el valor originales; una ausencia pesa `ABSENT_ENTRY_WEIGHT` sin llamar al `Weigher`. Caffeine lee `entry.weight`. | (a) `Weigher` sobre la clave codificada: el consumidor no conoce el formato de la clave. (b) Llamar al `Weigher` con la ausencia: `ClassCastException`. |
| D-39 | `keyPrefix` **obligatorio**, sin valor por defecto: es el namespace de la aplicación en claves, canal y métricas. | (a) Prefijo por defecto `sc`: dos servicios sobre el mismo Valkey comparten claves y canal (V-30). (b) Avisar solo con un WARN: se ignora en producción. |
| D-40 | `TTL_ONLY` solo con `invalidation.mode=ttl-only` y `invalidation.ttlOnly.acknowledgeStaleL1=true` en el archivo (DM-44; antes, fábrica explícita); `invalidateAll` marcado con `@DelicateSmartCacheApi` (`@RequiresOptIn(level = WARNING)`) en Kotlin y con KDoc/Javadoc de advertencia en Java. | (a) Sobrecarga sin bus: debilita la consistencia en silencio. (b) `invalidateAll` en una interfaz administrativa aparte: más superficie de API sin más seguridad. |
| D-41 | Publicación: `release.yml` construye, prueba, genera SBOM y **atestación de procedencia** (sin secretos); el mantenedor descarga esos artefactos, verifica la atestación, los firma con GPG en su máquina y los sube al Central Portal. No se publican artefactos compilados en la máquina del mantenedor (DM-42). | (a) Compilar y publicar desde la máquina del mantenedor: no hay correspondencia verificable entre el código y el binario. (b) Publicar desde CI con la clave en secretos de GitHub: contradice la política de workflows sin secretos (§2). |

---

## 5. Contratos públicos

### 5.1 Contrato del *loader* y de los valores (normativo)
| Situación | Comportamiento |
|---|---|
| Devuelve `null` | Sin `negativeCacheTtl` (por defecto): se devuelve `null` y **no se cachea** (ni L1 ni L2); cada llamada vuelve a invocar al *loader*. Con `negativeCacheTtl` > 0 (§6.7.1): se devuelve `null` y se guarda una **ausencia** con ese TTL en L2 y L1; mientras dure, `get(key, loader)` devuelve `null` **sin invocar** al *loader*. |
| Lanza excepción | Se propaga **tal cual** a todos los llamadores que comparten la carga; no se cachea; la entrada de *single-flight* se limpia. En Java: `CompletionStage` completado excepcionalmente con la excepción original como causa. |
| Excede `loadTimeout` | `LoaderTimeoutException`; no se cachea. El `loadTimeout` lo aplica **un solo dueño**: la corrutina de carga del *scope* de la caché (cubre L2 + *loader*). En la fachada Java, al vencer se llama `toCompletableFuture().cancel(true)` sobre el `CompletionStage` del *loader* (*best effort*: si el *loader* ignora la cancelación, sigue ejecutándose y su resultado se descarta). |
| Concurrencia | *Single-flight* por clave en el proceso: solo corre el *loader* del primer llamador. La carga compartida corre en el *scope* de la caché (`SupervisorJob`, *dispatcher* `Dispatchers.Default` salvo inyección) y **no hereda** elementos de contexto del llamador (D-11; sin MDC ni trazas, §1.3). Un *loader* Kotlin que bloquea (JDBC) debe envolverse en `withContext(Dispatchers.IO)` (KDoc). Cancelar a un llamador no cancela la carga (INV-I6). |
| Lectura concurrente con `put`/`invalidate` | Una lectura que empezó antes de que la invalidación llegue puede **devolver** el valor anterior (no hay lecturas linealizables, §6.1). Lo que se garantiza es que ese valor **no queda** en L1 (INV-I1) y no se escribe en L2 si el *ticket* ya es inválido (AT-K19). |
| Variantes | Kotlin: `suspend (K) -> V?`. Java: `Function<K, CompletionStage<V>>`. |
| Contrato del consumidor | `invalidate` debe ejecutarse **DESPUÉS del commit** en la fuente; la librería no puede garantizarlo (README y KDoc). |
| Valores | Los valores guardados en L1 se **comparten** entre llamadores: deben tratarse como **inmutables** (KDoc). |

### 5.2 API Kotlin (núcleo, paquete `api`)
```kotlin
public interface SmartCacheManager : AutoCloseable {
    public suspend fun start()
    public fun <K : Any, V : Any> cache(name: String, keyCodec: KeyCodec<K>, valueCodec: Codec<V>,
        configure: CacheConfig.Builder<K, V>.() -> Unit = {}): SmartCache<K, V>
    public val health: ManagerHealth
    public fun stats(): ManagerStats
    public fun asAsync(): AsyncSmartCacheManager
}
/** Modo PUBSUB (ADR-030): `keyPrefix` es parámetro posicional obligatorio (D-39). */
public fun smartCacheManager(l2Store: L2Store, invalidationBus: InvalidationBus, keyPrefix: String,
    configure: PubSubManagerConfig.Builder.() -> Unit = {}): SmartCacheManager
/** Modo TTL_ONLY (§6.7.4, D-40), interno: se activa desde el archivo (DM-44). Sin bus ni coordinador; su builder no tiene setters de canal. */
internal fun ttlOnlyCacheManager(l2Store: L2Store, keyPrefix: String,
    configure: TtlOnlyManagerConfig.Builder.() -> Unit = {}): SmartCacheManager
/** Valkey desde el archivo de configuración (DM-44): la vía habitual. */
public fun smartCacheManager(settings: SmartCacheSettings, keyPrefix: String): SmartCacheManager
/** Conexión Valkey ya construida (ADR-030), solo para `fromClients`. */
public fun smartCacheManager(connection: ValkeyConnection, keyPrefix: String,
    configure: PubSubManagerConfig.Builder.() -> Unit = {}): SmartCacheManager

public interface SmartCache<K : Any, V : Any> {
    public suspend fun get(key: K): V?                                  // L1 → L2; sin loader
    public suspend fun get(key: K, loader: suspend (K) -> V?): V?       // read-through
    public suspend fun put(key: K, value: V, ttl: kotlin.time.Duration? = null)   // @JvmSynthetic
    public suspend fun invalidate(key: K)
    @DelicateSmartCacheApi public suspend fun invalidateAll()           // O(keyspace), no atómica (D-20, D-40)
    public fun stats(): CacheStats
    public fun asBlocking(): BlockingSmartCache<K, V>   // KDoc: NO usar en event loops ni dentro de corrutinas
}
public interface Codec<V> {
    public fun encode(value: V): ByteArray
    public fun decode(bytes: ByteArray): V
    /** Formato de los bytes (D-33): OPAQUE (0, por defecto), JSON (1: `encode` devuelve exactamente un valor JSON
     *  en UTF-8), PROTOBUF (2), 3..255 propios. Fuera de 0..255 ⇒ `IllegalArgumentException` al crear la caché. */
    public val formatId: Int get() = WireFormats.OPAQUE
}
public object WireFormats { public const val OPAQUE: Int = 0; public const val JSON: Int = 1; public const val PROTOBUF: Int = 2; public const val CUSTOM_MIN: Int = 3 }
public interface KeyCodec<K> { public fun encode(key: K): String }     // la cadena codificada ≤ MAX_KEY_BYTES
public abstract class TypeRef<T>                                       // type token propio (M-4)
public fun interface CacheListener { public fun onEvent(event: CacheEvent) }
public enum class ReadFailurePolicy { FAIL_OPEN, FAIL_CLOSED }
public enum class WriteFailurePolicy { FAIL_OPEN, FAIL_CLOSED }
@RequiresOptIn(level = RequiresOptIn.Level.WARNING) public annotation class DelicateSmartCacheApi
```
`Codec.formatId` tiene implementación por defecto: los implementadores Java la heredan como método `default` (compilación con `-jvm-default=enable`, valor por defecto del compilador Kotlin 2.4; T-0.6 lo fija explícitamente).
Excepciones: `SmartCacheException` (base) → `L2UnavailableException`, `CodecException`, `LoaderTimeoutException`, `ValueTooLargeException`, `CacheClosedException`. **Ningún mensaje de excepción contiene claves ni valores, ni reenvía mensajes de Jackson, kotlinx, LZ4 o Glide**: mensaje fijo, y la causa es un `ThirdPartyFailure` saneado (D-36: mensaje = nombre cualificado de la clase original; conserva su *stack trace*; nunca encadena la excepción original). `ThirdPartyFailure` es `internal` y extiende `RuntimeException`. **Política de mensajes (DM-28)**: en inglés, una línea, máximo 120 caracteres ASCII; sin claves, valores, payloads, nombres de campos ni texto de negocio; puede nombrar el parámetro o el formato (`cacheName`, `PROTOBUF`).
`put` con `ttl ≤ 0` o `ttl > l2Ttl` ⇒ `IllegalArgumentException` (AT-C04); el TTL efectivo de L1 es `min(l1Ttl, ttl)`.

### 5.3 Fachada Java (núcleo, paquete `api.java`)
Sin lambdas de Kotlin; `@JvmStatic` en fábricas y `@JvmOverloads` donde hay opcionales; `Duration` es `java.time.Duration`. El snippet usa **solo núcleo y testkit**; la variante con Valkey está en §5.5 y en `examples/`.
```java
// snippet:start
InvalidationBus bus = new InMemoryBusHub().newBus();
AsyncSmartCacheManager manager = SmartCacheManagers.builder(new InMemoryL2Store(), bus, "demo").build();
manager.start().toCompletableFuture().join();
AsyncSmartCache<String, String> users = manager.cache("users", KeyCodecs.string(), new StringCodec());
CompletionStage<String> name = users.get("42", id -> repository.findNameAsync(id));
// snippet:end
```
Métodos de `AsyncSmartCache<K,V>`: `get(K)`, `get(K, Function<K, CompletionStage<V>>)`, `put(K, V)`, `put(K, V, Duration)`, `invalidate(K)`, `invalidateAll()`, `stats()`. Cancelar el `CompletableFuture` devuelto **no** cancela la carga compartida.

`AsyncSmartCacheManager`: `CompletionStage<Void> start()`; `<K, V> AsyncSmartCache<K, V> cache(String name, KeyCodec<K> keyCodec, Codec<V> valueCodec)`; `<K, V> AsyncSmartCache<K, V> cache(String name, KeyCodec<K> keyCodec, Codec<V> valueCodec, CacheConfig<K, V> config)`; `ManagerHealth health()`; `ManagerStats stats()`; `void close()`. Fábricas (ADR-030): `SmartCacheManagers.builder(L2Store, InvalidationBus, keyPrefix)` (PUBSUB) y `SmartCacheManagers.ttlOnlyBuilder(L2Store, keyPrefix)` (TTL_ONLY). `keyPrefix` es obligatorio en ambas (no hay sobrecarga sin él); su formato inválido lanza `IllegalArgumentException` al construir (AT-C01). Ambas devuelven un builder con los setters de `ManagerConfig.Builder` (con `java.time.Duration`) y `build(): AsyncSmartCacheManager`; el builder TTL_ONLY no tiene setters de canal. `CacheConfig.builder()` devuelve `CacheConfig.Builder<K, V>`. Las sobrecargas se escriben a mano (`@JvmOverloads` no aplica a interfaces). `Weigher<K, V>` es un `fun interface` propio de core.

### 5.4 Códecs
- Núcleo: `ByteArrayCodec`, `StringCodec(charset = UTF_8)` (ambos `formatId = WireFormats.OPAQUE`), `KeyCodecs` (`string()`, `long()`, `uuid()`), `TypeRef`. Un HTML/texto libre se cachea como `String` o `ByteArray`, sin parseo.
- **Tabla normativa códec → `formatId` → sobre** (D-33, §7.2):

| Códec | Módulo | `formatId` | Sobre sin compresión | Sobre con compresión |
|---|---|---|---|---|
| `ByteArrayCodec`, `StringCodec` | core | 0 (OPAQUE) | binario | binario |
| `jsonCodec<T>()`, `Jackson2Codecs.json(...)` | jackson2 | 1 (JSON) | JSON | binario |
| `jsonCodec<T>()`, `Jackson3Codecs.json(...)` | jackson3 | 1 (JSON) | JSON | binario |
| `KotlinxJsonCodec<T>` | kotlinx | 1 (JSON) | JSON | binario |
| `KotlinxProtobufCodec<T>` | kotlinx | 2 (PROTOBUF) | binario | binario |
| Códec propio del consumidor | — | el que declare (0 por defecto; 1 solo si cumple el contrato JSON) | JSON si es 1; si no, binario | binario |

- Jackson 2/3 (DM-8): si `jackson-module-kotlin` está en el classpath, el mapper por defecto lo registra por reflexión. Kotlin `jsonCodec<UserDto>()` y `jsonCodec<List<UserDto>>()` (`inline reified`); Java `Jackson2Codecs.json(UserDto.class)` / `json(new TypeRef<List<UserDto>>() {})` (y `Jackson3Codecs`). Gson se difiere a 0.2.0 (DM-40).
- **Seguridad**: sin serialización nativa de Java (AT-S01); Jackson sin tipado polimórfico por defecto (AT-S02, AT-S02b); `maxValueBytes` (AT-S03); *flags* reservados en el sobre (AT-S04).
- L1 guarda objetos; el formato solo importa en L2.
- **Formatos** (módulo `smart-cache-kotlinx`, DM-21, DM-29): `KotlinxJsonCodec<T>` y `KotlinxProtobufCodec<T>` con `T : @Serializable`; `inline fun <reified K : Any, reified V : Any> SmartCacheManager.cache(name: String, profile: CacheProfile = CacheProfile.SIMPLE_JSON, format: KotlinxFormat? = null, configure: CacheConfig.Builder<K, V>.() -> Unit = {}): SmartCache<K, V>` resuelve el serializador con `serializer<V>()`, elige `KotlinxJsonCodec` o `KotlinxProtobufCodec` según `format` o, si es `null`, según la fila «Formato» del perfil (§5.6), y aplica el perfil. `KotlinxFormat` = `JSON` | `PROTOBUF` (enum del módulo kotlinx). La clave se codifica con `KeyCodecs.string()`, `long()` o `uuid()` según `K` (`String`, `Long`, `java.util.UUID`); otro `K` ⇒ `IllegalArgumentException` (usar `manager.cache(name, keyCodec, valueCodec)`). Un fallo de decodificación se envuelve en `CodecException(reason = DECODE)` con mensaje fijo. `@OptIn(ExperimentalSerializationApi::class)` queda confinado a este módulo; la versión se fija en 1.11.0.
- **Tipos soportados por formato** (DM-27; verificado con kotlinx.serialization 1.11.0, V-26):

| Forma | JSON | PROTOBUF |
|---|---|---|
| Escalar raíz (`String`, `Int`, `Long`, `Boolean`) | ✅ | ✅ |
| Lista, lista vacía, `Set`, `Map` con cualquier clave, anidados | ✅ | ✅ |
| `Map` con valor `null` | ✅ | ✅ (solo codificación verificada; ida y vuelta en AT-TY02) |
| `null` dentro de una lista | ✅ | ❌ `UNSUPPORTED_SHAPE` |
| `null` raíz | nunca se guarda (ausencia, §5.1) | nunca se guarda |
| Polimorfismo (`sealed`) con `@SerialName` en cada subclase | ✅ escribe `type` con el nombre de serie | ✅ escribe el nombre de serie; renombrar la clase no rompe datos (V-27). Sin `@SerialName`: rechazado al construir (AT-TY05) |
| Propiedad nulable en clase `@Serializable` | ✅ | ✅ (verificado, V-26) |
| Colección nulable (`List?`, `Set?`, `Map?`) | ✅ | ❌ una colección vacía se lee como `null` (corrupción silenciosa). Rechazada al construir (AT-TY06) |
| Cadena con surrogate suelto (`\uD800`) | ✅ | ❌ se escribe `?` (corrupción silenciosa). Límite documentado; sin validación por valor (R-42) |

  Reglas: `put` con una forma no soportada lanza `CodecException(UNSUPPORTED_SHAPE)` y no escribe nada (§6.4); por tanto la librería nunca deja en L2 un valor PROTOBUF con esas formas, y uno inyectado por otro escritor se trata como entrada no confiable (§7.2). Un `loader` que la devuelve entrega el valor **sin cachearlo** y emite `CodecError(UNSUPPORTED_SHAPE)`. No hay cambio automático de formato (D-32). Los tipos de Jackson siguen REQ-003.
  **Validación al construir la caché** (AT-TY05, AT-TY06, AT-TY09; DM-32, DM-33): se recorre el `descriptor` del serializador **en profundidad, recursivamente por `getElementDescriptor(i)` y por las subclases de `PolymorphicKind.SEALED`, con un conjunto de `serialName` visitados** (un `serialName` ya visitado no se vuelve a recorrer). Cada subclase de un `PolymorphicKind` debe tener `@SerialName` (su nombre de serie difiere del nombre cualificado de la clase); si no ⇒ `IllegalArgumentException`. Con PROTOBUF: una colección nulable ⇒ `IllegalArgumentException`; un tipo recursivo (el recorrido encuentra un `serialName` que ya está en la rama actual) ⇒ `IllegalArgumentException` (el decodificador ProtoBuf no tiene límite de profundidad; JSON queda protegido por `MAX_JSON_DEPTH`, §7.2). `PolymorphicKind.OPEN` (polimorfismo abierto) ⇒ `IllegalArgumentException` en ambos formatos. Los mensajes siguen DM-28. **Reglas de evolución del esquema** (normativas; se documentan en `docs/codec-kotlinx.md`, T-8.4): (1) un número de campo no se reutiliza nunca; (2) un campo retirado se documenta con su número y su nombre (kotlinx no tiene `reserved`); (3) no se cambia el tipo de un campo existente; (4) un campo nuevo debe tener valor por defecto: un lector antiguo lo ignora, y un lector nuevo que lo necesite sin defecto falla con `MissingFieldException` (ver AT-P06); (5) el valor `0` de un `enum` es `UNSPECIFIED`; (6) un cambio de significado sin cambio de forma exige subir `schemaVersion` (D-10). **Reglas para JSON**: propiedades nuevas opcionales con valor por defecto; `ignoreUnknownKeys = true`; sin tipo discriminador polimórfico.
- **Compresores** (interfaz del núcleo, sin dependencias; DM-22, D-27):
```kotlin
public interface Compressor {
    /** 1 = LZ4 (módulo oficial) y 2 = ZSTD (reservado para 0.2.0); 3..255 = compresores propios. Único por manager. */
    public val wireId: Int
    public fun compress(input: ByteArray): ByteArray
    /** [originalSize] lo lee el envelope y se valida antes de llamar (§6.7.2). Lanza si la salida no mide exactamente [originalSize]. */
    public fun decompress(input: ByteArray, originalSize: Int): ByteArray
}
```
- **Módulo `smart-cache-compression`** (DM-22, DM-40): `Lz4.compressor()` (wireId 1). Dependencia `implementation`: `at.yawk.lz4:lz4-java:1.15.0` (V-23). `Zstd` no existe en 0.1.0. El registro desde el archivo (`compressors.<wireId>`, DM-44) acepta wireId 1 **solo** si `c` implementa la interfaz interna `OfficialCompressor` (`@InternalSmartCacheApi`, en core; la implementa `Lz4.compressor()`), rechaza siempre el 2 y acepta 3..255 para compresores propios; cualquier otro caso ⇒ `IllegalArgumentException` con mensaje `wireId <regla>`. **Descartado**: `io.airlift:aircompressor` (V-24).

### 5.5 Configuración y camino feliz medible
- **Camino feliz de core** (incluye crear el manager; excluye imports y el cuerpo del *loader*): ≤ `HAPPY_PATH_MAX_LINES_KOTLIN` = 10 líneas en Kotlin y ≤ `HAPPY_PATH_MAX_LINES_JAVA` = 14 en Java, entre marcadores `// snippet:start` / `// snippet:end`. Lo extrae `verifySnippetBudget` de AT-K01 y AT-J01 (que usan testkit; cuenta líneas no vacías, sin comentarios ni imports), y ese mismo fragmento va al README.
```kotlin
// snippet:start
val bus = InMemoryBusHub().newBus()
val manager = smartCacheManager(InMemoryL2Store(), bus, "demo")
manager.start()
val users = manager.cache("users", KeyCodecs.string(), StringCodec())
val name = users.get("42") { id -> repository.findName(id) }
// snippet:end
```
- **Variante de producción con Valkey** (módulo `smart-cache-valkey`, con Jackson 2 para DTO): se compila en `examples/` (T-10.4) y el README la enlaza. Tiene su propio presupuesto, `HAPPY_PATH_MAX_LINES_PRODUCTION` = 12 líneas, medido por `verifySnippetBudget` sobre `examples/` (AT-K21). Las credenciales se leen del entorno; nunca se escriben en el código.
```kotlin
// snippet:start
// Endpoints, modo, TLS y nombres de variables de credenciales vienen de SMARTCACHE_CONFIG (DM-44)
val manager = smartCacheManager(SmartCacheSettings.load(), "orders-svc")
manager.start()
val users = manager.cache("users", KeyCodecs.string(), jsonCodec<UserDto>())   // smart-cache-jackson2
// snippet:end
```
- Todo parámetro tiene valor por defecto (§6.6) y se valida al construir con mensaje claro (§5.6).
- **Perfiles** (DM-31): `CacheConfig.Builder.profile(CacheProfile)`. Sin llamar a `profile`, rige `SIMPLE_JSON`: valores de §6.6, sin compresión y sin guardar nulos (DM-33). Tabla de valores en §5.6. Reglas: (a) un valor fijado explícitamente gana siempre al perfil, sea cual sea el orden de las llamadas; (b) ningún perfil activa compresión (DM-43): `BALANCED` y `LARGE_PAYLOADS` no fijan compresor. La compresión se elige por caché entre los compresores registrados en el manager (mapa wireId → compresor, `compressors.<wireId>` del archivo, DM-44; reglas de wireId de §5.4); si una caché pide un compresor no registrado ⇒ `IllegalStateException` al llamar a `cache(...)`; (c) `LARGE_PAYLOADS` exige `maximumWeight` + `weigher` (sin peso no hay límite de memoria con objetos grandes); si falta ⇒ `IllegalArgumentException`; (d) la fila «Formato» solo la usa la fábrica `cache<K, V>(name, profile, format)` de `smart-cache-kotlinx` para elegir el códec; con `cache(name, keyCodec, valueCodec)` el formato es el del códec (D-33).
- **Camino feliz recomendado** (con JSON, el módulo `smart-cache-kotlinx` y LZ4 pedido por la caché; no cuenta para ningún presupuesto):
```kotlin
val manager = smartCacheManager(SmartCacheSettings.load(), "orders-svc")
val users = manager.cache<String, UserDto>("users", CacheProfile.BALANCED)   // smart-cache-kotlinx; UserDto es @Serializable. BALANCED no activa compresión: la caché la pide en el archivo (cache.users.compressor, DM-44)
```

### 5.6 SPI, configuración, eventos y ciclo de vida (normativo)

**SPI (Kotlin; en 0.1.0 no se soportan implementaciones en Java)**
```kotlin
public enum class SetMode { ALWAYS, IF_ABSENT }
public interface L2Store : AutoCloseable {
    public suspend fun get(key: String): ByteArray?
    /** Returns true if the value was written, false if [SetMode.IF_ABSENT] found an existing key. */
    public suspend fun set(key: String, value: ByteArray, ttlMillis: Long, mode: SetMode): Boolean
    public suspend fun delete(key: String)                 // idempotente
    public suspend fun deleteByPrefix(prefix: String)      // SCAN + UNLINK por lotes; O(keyspace)
}
public fun interface BusListener { public fun onMessage(payload: ByteArray) }   // sin bloquear
public interface InvalidationBus : AutoCloseable {
    /** Returns once the subscription is confirmed; throws otherwise. Delivers sequentially to [listener]. */
    public suspend fun start(listener: BusListener)
    /** Returns when the transport accepted the payload; throws on failure. */
    public suspend fun publish(payload: ByteArray)
}
```
Los errores de `L2Store`/`InvalidationBus` se lanzan como cualquier `Exception`; el núcleo los mapea (`L2UnavailableException`). El núcleo aplica `l2RequestTimeout`, `invalidateAllTimeout` y `publishTimeout` (§6.3, `L2Gateway`); los adaptadores no aplican timeouts propios.

**Puerto de Valkey (módulo valkey)**
```kotlin
internal interface ValkeyCommands : AutoCloseable {
    suspend fun get(key: String): ByteArray?
    suspend fun set(key: String, value: ByteArray, ttlMillis: Long, onlyIfAbsent: Boolean): Boolean
    suspend fun unlink(keys: List<String>)                     // en cluster, el cliente GLIDE reparte por slot (V-28 G3)
    suspend fun updatePassword(newPassword: CharArray)         // solo cliente; nombre sujeto a V-31 (S-1)
    /** Una página de SCAN. `cursor = null` empieza; `ScanPage.nextCursor = null` indica fin. Sin bucle: el bucle vive en ValkeyL2Store. */
    suspend fun scanPage(cursor: ScanCursor?, pattern: String, count: Int): ScanPage
    suspend fun publish(channel: String, payload: ByteArray)  // el adaptador llama a GLIDE como publish(payload, channel) (DM-38)
    suspend fun subscribe(channel: String)
    fun tryNextMessage(): ByteArray?                           // no bloqueante (tryGetPubSubMessage, DM-34); null si no hay
    fun pendingMessageCount(): Int
}
internal class ScanCursor(val token: Any)                      // opaco: GlideString (standalone) o ClusterScanCursor (cluster)
internal data class ScanPage(val keys: List<String>, val nextCursor: ScanCursor?)
public enum class ValkeyMode { STANDALONE, CLUSTER }
public data class HostAndPort(val host: String, val port: Int)
public class ValkeyConnection : AutoCloseable {
    public companion object {
        @JvmStatic internal fun builder(): Builder   // interno (DM-44): la configuración pública es el archivo
        /** Clientes del consumidor: TLS, ACL y rotación son responsabilidad suya (KDoc). No se cierran. */
        @JvmStatic public fun fromClients(commandClient: BaseClient, subscriberClient: BaseClient): ValkeyConnection
    }
    public class Builder {
        public fun mode(mode: ValkeyMode): Builder                          // obligatorio
        public fun addresses(vararg nodes: HostAndPort): Builder             // ≥ 1; sin duplicados
        public fun credentials(username: String, password: CharArray): Builder  // obligatorio salvo insecureForLocalDevelopment(); copia defensiva (ADR-030)
        public fun requestTimeout(timeout: java.time.Duration): Builder      // opcional; por defecto el de GLIDE
        public fun insecureForLocalDevelopment(): Builder                    // interno (DM-44): desactiva TLS y hace opcionales las credenciales; la vía pública es valkey.insecureForLocalDevelopment=true
        public fun build(): ValkeyConnection
    }
    public fun refreshClientPassword(newPassword: CharArray)                 // solo conexiones creadas por builder(); cambia el cliente, no la ACL del servidor (ADR-030, V-31)
    public fun l2Store(): L2Store
    public fun invalidationBus(): InvalidationBus
}
public fun smartCacheManager(connection: ValkeyConnection, keyPrefix: String, configure: PubSubManagerConfig.Builder.() -> Unit = {}): SmartCacheManager
```
**Reglas del *builder* (DM-20, DM-44)**: TLS está **siempre activo** salvo `valkey.insecureForLocalDevelopment=true` en el archivo; no hay forma de desactivar TLS manteniendo el modo de producción. `build()` lanza `IllegalArgumentException` (mensaje `<campo> <regla>`, DM-28) si falta `mode`, si no hay direcciones, si hay direcciones duplicadas, si un puerto está fuera de 1..65535, si un host está vacío o si faltan credenciales sin `insecureForLocalDevelopment()`. Con `insecureForLocalDevelopment()`, cada `build()` registra un único WARN `"insecure Valkey connection: TLS disabled (local development only)"`; si alguna dirección no es loopback, el WARN añade `"; non-loopback host: <host>"` (no se bloquean hosts de contenedor ni de red local: rompería Docker Compose y Testcontainers). La validación de certificados usa las raíces de confianza que GLIDE usa por defecto (las determina S-1 (c) y se documentan en `operations.md`); una CA propia o mTLS exigen `fromClients` (§1.3). `refreshClientPassword` llama al método de rotación de GLIDE (V-31) sobre los **dos** clientes, en el orden suscriptor → comando, sin rollback automático (ADR-030); sobre una conexión de `fromClients` lanza `IllegalStateException`. El `CharArray` de `credentials` y de `refreshClientPassword` se copia defensivamente: la librería nunca modifica el array del llamador y borra solo su copia tras entregarla a GLIDE; si GLIDE exige `String`, la conversión queda dentro del adaptador y esa copia no se puede borrar (se confirma en S-1 (b)). La contraseña nunca aparece en mensajes, `toString()` ni logs.
`ValkeyConnection` creada con el *builder* crea **dos** clientes (comandos+publicación, y suscriptor dedicado) con la misma configuración de seguridad y es dueña de ambos; `smartCacheManager(connection, keyPrefix)` la registra para cerrarla al cerrar el manager. Con `fromClients(commandClient, subscriberClient)`: el suscriptor **debe** ser dedicado y sin *callback*; no se cierran; el KDoc indica que TLS, ACL y rotación los configura el consumidor y enlaza `docs/operations.md`.
**Adaptadores (D-8, R-3)**: `GlideStandaloneCommands` y `GlideClusterCommands` (paquete `...valkey.glide`), uno por modo, sin ramas por tipo de cliente y sin bucles; la paginación de `SCAN`, el reparto por lotes y el mapeo de errores viven en `ValkeyL2Store`/`ValkeyInvalidationBus`, que se prueban con `FakeValkeyCommands`. `fromClients` elige el adaptador por el tipo concreto del cliente (`GlideClient` ⇒ standalone; `GlideClusterClient` ⇒ cluster; otro ⇒ `IllegalArgumentException`).

**`ManagerConfig.Builder`** (setters con `java.time.Duration`; DSL con extensiones Kotlin)
| Campo | Tipo | Defecto | Validación |
|---|---|---|---|
| `keyPrefix` | `String` | **sin valor por defecto: obligatorio** (D-39) | `[A-Za-z0-9_.-]{1,32}` (sin comodines de `SCAN`); ausente ⇒ `IllegalArgumentException("keyPrefix must be set")` al construir el manager |
| `instanceLabel` | `String?` | `null` | `[A-Za-z0-9_.-]{1,64}`; solo aparece en el log INFO de arranque junto al `originId` (auditoría, §8.1) |
| `heartbeatInterval` | `Duration` | 5 s | > 0 |
| `heartbeatTimeout` | `Duration` | 15 s | ≥ `HEARTBEAT_TIMEOUT_MIN_INTERVALS` × `heartbeatInterval` × (1 + `HEARTBEAT_JITTER_RATIO`) |
| `gapEpisodesBeforeDegrading` | `Int` | `DEFAULT_GAP_EPISODES_BEFORE_DEGRADING` (3) | ≥ 1 (1 = degradar ante el primer episodio de hueco) |
| `gapWindow` | `Duration` | `DEFAULT_GAP_WINDOW` (60 s) | > `heartbeatInterval` × (1 + `HEARTBEAT_JITTER_RATIO`) |
| `publishTimeout` | `Duration` | 2 s | > 0 |
| `startTimeout` | `Duration` | 10 s | > 0 y < `heartbeatTimeout` |
| `l2RequestTimeout` | `Duration` | 1 s | > 0 |
| `invalidateAllTimeout` | `Duration` | `DEFAULT_INVALIDATE_ALL_TIMEOUT` (10 min) | > 0; solo se aplica a `deleteByPrefix` (§6.3) |
| `l2FailuresToOpen` | `Int` | `DEFAULT_L2_FAILURES_TO_OPEN` (5) | ≥ 1 (§6.8) |
| `l2CircuitOpenInitial` | `Duration` | `DEFAULT_L2_CIRCUIT_OPEN_INITIAL` (1 s) | > 0 |
| `l2CircuitOpenMax` | `Duration` | `DEFAULT_L2_CIRCUIT_OPEN_MAX` (30 s) | ≥ `l2CircuitOpenInitial` |
| `failOnBusUnavailable` | `Boolean` | `false` | — |
| `compressor(Compressor)` | — | ninguno | Interno (DM-44): el compresor se configura en el archivo (`compressors.<wireId>`). Reglas de wireId de §5.4; duplicado ⇒ `IllegalArgumentException`. |
| `addListener(CacheListener)` | — | ninguno | — |
| `onClose(AutoCloseable)` | — | ninguno | se cierra al cerrar el manager |

**Setters de grupo (ADR-030)**: `heartbeat(interval, timeout)`, `gaps(episodesBeforeDegrading, window)` y `circuit(failuresToOpen, initial, max)` reemplazan sus campos a la vez; si no se llaman, quedan los defaults de §6.6. `l1Ttl` y `l2Ttl` siguen siendo setters separados, validados en `cache(...)`.
**Modo `TTL_ONLY`** (DM-25, D-40, §6.7.4): solo con `ttlOnlyCacheManager(l2Store, keyPrefix) { … }` (Java: `SmartCacheManagers.ttlOnlyBuilder(l2Store, keyPrefix)`). Su builder (`TtlOnlyManagerConfig.Builder`) no tiene `heartbeat`, `gaps`, `publishTimeout`, `startTimeout` ni `failOnBusUnavailable`: usarlos es un error de compilación (AT-T03), no una excepción en ejecución. `addListener` se acepta; el listener nunca recibe eventos de canal (§6.7.4). El cortacircuitos de L2 rige igual que en `PUBSUB`.

**`CacheConfig.Builder<K, V>`**
| Campo | Tipo | Defecto | Validación |
|---|---|---|---|
| `maximumEntries` | `Long` | `DEFAULT_L1_MAXIMUM_ENTRIES` **solo si no se indica `maximumWeight`** | > 0; excluyente con `maximumWeight` |
| `maximumWeight` + `weigher` | `Long` + `Weigher<K, V>` | — | > 0; `weigher` obligatorio si se usa |
| `l1Ttl` | `Duration` | 30 s | > 0 y ≤ `l2Ttl` |
| `l2Ttl` | `Duration` | 10 min | > 0 |
| `l2TtlJitterRatio` | `Double` | 0,10 | 0 ≤ ratio < 1 |
| `loadTimeout` | `Duration` | 5 s | > 0 |
| `maxValueBytes` | `Int` | 1 MiB | > 0 |
| `schemaVersion` | `String` | "1" | `[A-Za-z0-9_.-]{1,32}`. La clave y los mensajes usan `effectiveSchemaVersion` (D-34, §7.1), calculada por el núcleo; el consumidor no la fija. |
| `readFailurePolicy` | `ReadFailurePolicy` | `FAIL_OPEN` | — |
| `profile(CacheProfile)` | `CacheProfile` | `SIMPLE_JSON` | Rellena compresión, umbral, tamaños, TTL y ausencias no fijados explícitamente (tabla abajo). El formato lo fija el códec (D-33). |
| `writeFailurePolicy` | `WriteFailurePolicy` | `FAIL_CLOSED` | Solo afecta a `put`; `invalidate` siempre lanza (§6.4). DM-30. |
| `compressor` | `Compressor?` | `null` (sin compresión) | Debe estar registrado en el manager; si no, `IllegalStateException` al llamar a `cache(...)`. |
| `minCompressionSizeBytes` | `Int` | 1 024 | ≥ 0; sin efecto si no hay compresor. |
| `negativeCacheTtl` | `Duration?` | `null` (desactivada) | > 0 y ≤ `l2Ttl` (§6.7.1). |

**Configuración por archivo (DM-44).** La conexión a Valkey, el modo de invalidación y los compresores se leen de un archivo `java.util.Properties` (sin dependencias nuevas). Su ruta va en la variable de entorno `SMARTCACHE_CONFIG`; `SmartCacheSettings.load()` lo lee al arrancar. Las claves son una lista cerrada: una clave desconocida lanza `IllegalArgumentException` con su nombre. Ningún endpoint, puerto, modo ni nombre de credencial va en código. L2 es obligatorio en esta versión: no hay modo solo L1 ni solo L2.

| Clave | Valor | Defecto | Regla |
|---|---|---|---|
| `valkey.endpoints` | `host:puerto` separados por comas | obligatoria | ≥ 1; puerto 1…65535; sin duplicados |
| `valkey.mode` | `standalone` o `cluster` | obligatoria | — |
| `valkey.tls` | `true` o `false` | `true` | `false` solo con `valkey.insecureForLocalDevelopment=true` |
| `valkey.insecureForLocalDevelopment` | `true` o `false` | `false` | `true` avisa en WARN (AD-19) |
| `valkey.username.env` | nombre de variable de entorno | obligatoria salvo con `insecureForLocalDevelopment=true` | La variable debe existir al arrancar |
| `valkey.password.env` | nombre de variable de entorno | igual que `valkey.username.env` | Un valor literal (`valkey.password`) se rechaza |
| `valkey.requestTimeout` | duración | la de GLIDE | > 0 |
| `invalidation.mode` | `pubsub` o `ttl-only` | `pubsub` | DM-25 |
| `invalidation.ttlOnly.acknowledgeStaleL1` | `true` | — | Obligatoria con `ttl-only`; sin ella ⇒ error al arrancar; el modo se registra en INFO |
| `compressors.<wireId>` | nombre integrado (`lz4`) | ninguno | wireId 1 solo admite `lz4` (regla de §5.4, pendiente de decisión) |
| `cache.<nombre>.compressor` | wireId registrado | sin compresión | Debe existir en `compressors.*` |

**Perfiles** (DM-31). Valores iniciales; solo T-9.5 puede cambiarlos, por ADR-021 y con la regla de §6.7.3.
| Campo | `SIMPLE_JSON` | `BALANCED` | `HIGH_THROUGHPUT` | `LARGE_PAYLOADS` |
|---|---|---|---|---|
| Formato (solo fábrica `cache<K, V>` de kotlinx, §5.4) | JSON | JSON | PROTOBUF | PROTOBUF |
| Compresor | ninguno | ninguno | ninguno | ninguno; LZ4 solo si se configura (DM-43) |
| `minCompressionSizeBytes` | — | 2 048 | — | 16 384 |
| `maxValueBytes` | 1 MiB | 1 MiB | 1 MiB | 16 MiB |
| `maximumEntries` (si no hay `maximumWeight`) | 10 000 | 10 000 | 10 000 | ninguno: exige `maximumWeight` |
| `l1Ttl` / `l2Ttl` | 30 s / 10 min | 30 s / 10 min | 30 s / 10 min | 30 s / 10 min |
| `loadTimeout` | 5 s | 5 s | 5 s | 10 s |
| `negativeCacheTtl` | nulo | nulo | nulo | nulo |

Los timeouts de L2 (`l2RequestTimeout`, `publishTimeout`) son del manager y ningún perfil los fija.

`cacheName` ∈ `[A-Za-z0-9_.-]{1,64}`; nombre duplicado en un manager ⇒ `IllegalStateException`. Cada violación lanza `IllegalArgumentException` cuyo mensaje nombra el parámetro y la regla (sin valores del consumidor).

**Ciclo de vida**: estados `NEW → STARTED → CLOSED`. Al pasar a `STARTED` se registra en INFO, una sola vez: `smart-cache started keyPrefix=<keyPrefix> originId=<uuid> instance=<instanceLabel|->` (auditoría, §8.1). Operaciones de caché en `NEW` ⇒ `IllegalStateException("start() must be called")`; en `CLOSED` ⇒ `CacheClosedException`. `close()` es idempotente, cancela el *scope* (los llamadores con cargas en vuelo reciben `CacheClosedException`) y cierra solo lo que el manager creó o se registró con `onClose`; **nunca** cierra el `L2Store`/`InvalidationBus` pasados a `smartCacheManager(l2Store, bus)`. `ManagerHealth` = `Healthy` | `Degraded(reason: DegradedReason)` con `DegradedReason` ∈ {`GAP_STORM`, `SILENCE`, `STARTUP_UNCONFIRMED`, `COORDINATOR_OVERFLOW`}; en Java `isHealthy()` y `degradedReason()`.

**`CacheEvent`** (sellado; ningún campo contiene claves ni valores). `L1Hit`, `L2Hit` y `Miss` **no** son eventos: solo incrementan `CacheStats` (cero asignaciones en el *hit* de L1).
| Evento | Disparador | Campos | Contador de `CacheStats` |
|---|---|---|---|
| `LoadSucceeded` | *loader* devolvió valor no nulo | `cacheName`, `durationNanos` | `loadSuccesses` |
| `LoadReturnedNull` | *loader* devolvió `null` | `cacheName`, `durationNanos` | `loadNulls` |
| `LoadFailed` | *loader* lanzó | `cacheName`, `durationNanos`, `errorType` (nombre simple de la clase) | `loadFailures` |
| `LoaderTimedOut` | superado `loadTimeout` | `cacheName` | `loadTimeouts` |
| `L2Error` | fallo o timeout de L2 (no cuenta el cortocircuito) | `cacheName`, `operation`, `errorType` | `l2Errors` |
| `CodecError` | sobre ilegible o fallo de `Codec` | `cacheName`, `reason` | `codecErrors` (y por motivo) |
| `ValueRejected` | valor > `maxValueBytes` | `cacheName`, `sizeBytes`, `limitBytes` | `valuesRejected` |
| `PopulateSkipped` | no se pobló L1 | `cacheName`, `reason` ∈ {`TICKET_INVALID`, `DEGRADED`, `NOT_APPLIED`, `INVALID_WEIGHT`} | `populatesSkipped` (y por motivo) |
| `InvalidationSent` | mensaje publicado y confirmado | `cacheName`, `keyCount` | `invalidationsSent` |
| `InvalidationReceived` | mensaje ajeno aplicado | `cacheName`, `keyCount`, `originId`, `type` ∈ {`INVALIDATE`, `INVALIDATE_ALL`} | `invalidationsReceived` |
| `InvalidationNotConfirmed` | `publishTimeout` sin confirmar | `cacheName` | `invalidationsNotConfirmed` |
| `SequenceGapDetected` | salto de `sequence` | `originId` | `sequenceGaps` (manager) |
| `ChannelSilenceDetected` | silencio > `heartbeatTimeout` | `silenceMillis` | `silenceDetections` (manager) |
| `Degraded` / `Recovered` | cambio de salud | `reason` / — | `degradedTransitions`, `degradedMillis` (manager) |
| `MessageIgnored` | mensaje descartado (§6.3) | `reason` ∈ {`FUTURE_VERSION`, `MALFORMED`, `UNKNOWN_CACHE`, `STALE`, `DUPLICATE`, `SEQUENCE_JUMP`, `FORGED_OWN_ORIGIN`}, `originId` (`null` si no se pudo leer) | `messagesIgnored` (manager, y por motivo) |
| `L2CircuitOpened` / `L2CircuitClosed` | cambio de estado del cortacircuitos (§6.8) | `openForMillis` / — | `l2CircuitOpenTransitions` (manager) |

Un cortocircuito (operación rechazada sin contactar L2 porque el cortacircuitos está abierto) **no** emite `L2Error`; incrementa `l2ShortCircuited` (manager) y, para la lectura, sigue la política de §6.4 como un fallo de L2.

**Estadísticas** (`LongAdder` por contador, sin asignaciones; `stats()` devuelve una instantánea inmutable):
- `CacheStats` (por caché, `SmartCache.stats()`): `l1Hits`, `l2Hits`, `misses`, `negativeHits`, `loadSuccesses`, `loadNulls`, `loadFailures`, `loadTimeouts`, `loadDurationNanosTotal`, `l2Errors`, `codecErrors`, `codecErrorsByReason: Map<String, Long>`, `valuesRejected`, `populatesSkipped`, `populatesSkippedByReason: Map<String, Long>`, `invalidationsSent`, `invalidationsReceived`, `invalidationsNotConfirmed`, `negativeCachedWrites`, `compressedWrites`, `uncompressedWrites`, `compressionSavedBytesTotal`, `encodeNanosTotal`, `decodeNanosTotal`, `compressNanosTotal`, `decompressNanosTotal`. Los ocho últimos solo cambian en la ruta de L2 (DM-26). Las claves de los mapas son los nombres de los valores de enumeración de §6.6.
- `ManagerStats` (`SmartCacheManager.stats()`): `sequenceGaps`, `gapEpisodes`, `silenceDetections`, `degradedTransitions`, `degradedMillis`, `messagesIgnored`, `messagesIgnoredByReason: Map<String, Long>`, `l2CircuitOpenTransitions`, `l2ShortCircuited`, `l2CircuitOpen: Boolean`, `publishQueueDepth`, `coordinatorQueueDepth`, `schemaSyncQueueDepth`, `invalidationPublishOverflows`.

## 6. Modelo de consistencia

### 6.1 Garantías documentadas
- **G1 — Una entrada de L1 nunca vive más de `l1Ttl`** (30 s por defecto) ni más allá del `expiresAt` de su sobre en L2, haya o no canal. Con el canal sano, una invalidación la elimina antes (≤ `publishTimeout` tras el `put`/`invalidate`); la detección de pérdida solo **acorta** la ventana (vacía L1 al detectar, ≤ `heartbeatTimeout` + `WATCHDOG_PERIOD`). **Excepciones sobre L2**, cuyo límite es `l2Ttl` (o `negativeCacheTtl` para ausencias): (a) la carrera cache-aside de §6.3; (b) un `put`/`invalidate` cuyo fallo de L2 se notificó al llamador (`L2UnavailableException`) o se ignoró con `writeFailurePolicy = FAIL_OPEN`; (c) un *failover* de Valkey que pierde la última escritura confirmada por el primario anterior (replicación asíncrona, V-32). Para reducir la staleness, baja `l1Ttl` y `l2Ttl` (`docs/consistency.md`).
- **G2 — L2 es la fuente de verdad del caché** (primario único; sin lectura de réplicas), con la excepción (c) de G1.
- **G3 — Fallo seguro**: ante hueco de secuencia, silencio del canal o fallo de publicación, el siguiente mensaje, el *heartbeat* o el *watchdog* provocan el vaciado de L1.
- **G4 — Lecturas concurrentes**: una lectura solapada con un `put`/`invalidate` puede devolver el valor anterior o el nuevo; nunca deja el anterior en L1 (INV-I1) y no lo escribe en L2 si su *ticket* ya es inválido. Al retornar `put`/`invalidate`, las lecturas **locales** posteriores no ven el valor anterior (AT-D14); las de otras instancias, tras `publishTimeout` con el canal sano.
- **G5 — Mensajes del canal no autenticados** (§7.4): un cliente con `PUBLISH` sobre el canal no escribe valores en L2, pero puede: vaciar L1 (`INVALIDATE_ALL`); suprimir invalidaciones de un origen mientras repite mensajes con su `sequence` (la cota es `l1Ttl` de G1, no `MESSAGE_MAX_AGE_MILLIS`); y provocar borrados de claves de la propia aplicación en L2 mediante el *schema-sync* de INV-I9 (consecuencia: *misses*, no datos incorrectos). Cada descarte sospechoso es visible (`MessageIgnored`).
- Consistencia **eventual**; no hay lecturas linealizables.

### 6.2 Invariantes (cada una con una prueba nombrada con su ID; ver ACCEPTANCE-TESTS §9)
- **INV-I1** Una invalidación recibida no es deshecha por una carga que empezó antes de recibirla (*stale populate*); vale incluso si la invalidación llega **entre** la validación del *ticket* y la inserción (INV-I1b).
- **INV-I2** El `PUBLISH` ocurre **después** de que la escritura/borrado en L2 es visible, para `put`, `invalidate` y el `INVALIDATE_ALL` final de `invalidateAll`. El aviso previo de `invalidateAll` (§6.3) se publica **antes** del `deleteByPrefix` a propósito: su única función es vaciar L1 durante el barrido; no transporta datos de L2 y no está cubierto por esta garantía.
- **INV-I3** Todo mensaje del bus lleva `originId` y `sequence` monótona por origen; un hueco (salto ≤ `MAX_SEQUENCE_JUMP`) implica pérdida ⇒ vaciar L1. **Excepción**: un salto mayor que `MAX_SEQUENCE_JUMP` se descarta como `MessageIgnored(SEQUENCE_JUMP)` sin vaciar L1 ni avanzar la secuencia: si disparara un hueco, tres mensajes falsificados llevarían a toda la flota a `DEGRADED` (R-44); su efecto queda acotado por `l1Ttl` (G1).
- **INV-I4** Con el canal degradado, L1 no se **puebla**; al recuperarse se vacía de nuevo. Vale también frente a una carga ya validada cuando llega la degradación (INV-I4b).
- **INV-I5** Una sola corrutina emisora asigna `sequence` y publica secuencialmente.
- **INV-I6** La cancelación de un llamador no cancela la carga compartida.
- **INV-I7** `close()` es idempotente y libera solo lo que la librería creó.
- **INV-I8** Con `FAIL_OPEN`, un fallo de L2 **en lectura** nunca propaga excepción: se trata como *miss* e invoca al *loader*.
- **INV-I9** Una invalidación enviada por una instancia con distinta `effectiveSchemaVersion` (D-34) hace que el receptor evicte su L1 de inmediato, borre **su** clave L2 y vuelva a evictar su L1 **después** del borrado.
- **INV-I10** Un mensaje con el `originId` propio cuya `sequence` es mayor que `lastAssignedSequence()` del publisher nunca refresca la prueba de vida (`lastOwnMessageSeenAt`) ni cuenta para la recuperación: se descarta con `MessageIgnored(FORGED_OWN_ORIGIN)`. Un mensaje propio con `sequence` ≤ `lastAssignedSequence()` se trata como propio aunque su publicación haya fallado, y sí refresca la prueba de vida: esa ventana es el residuo documentado de G5.

### 6.3 Pseudocódigo normativo

**Tracker de invalidaciones (INV-I1)**
```
InvalidationTracker (uno por manager):
  stripeCounters = AtomicLongArray(TRACKER_STRIPE_COUNT)
  cacheCounters  = ConcurrentHashMap<String, AtomicLong>()      // una entrada por cacheName registrado, creada en cache(...)
  managerCounter = AtomicLong(0)
  stripeIndexOf(cacheName, encodedKey) = Math.floorMod(31 * cacheName.hashCode() + encodedKey.hashCode(), TRACKER_STRIPE_COUNT)
  issueTicket(cacheName, encodedKey)   = Ticket(cacheName, stripeIndex = stripeIndexOf(...), stripeValue = stripeCounters[stripeIndex],
                                                cacheValue = cacheCounters[cacheName].get(), managerValue = managerCounter.get())
  isTicketValid(ticket)                = stripeCounters[ticket.stripeIndex] == ticket.stripeValue
                                         && cacheCounters[ticket.cacheName].get() == ticket.cacheValue
                                         && managerCounter.get() == ticket.managerValue
  markKeyInvalidated(cacheName, encodedKey) = stripeCounters[stripeIndexOf(...)].incrementAndGet()   // SIEMPRE antes de evictar L1
  markCacheInvalidated(cacheName)      = cacheCounters[cacheName].incrementAndGet()                 // invalidateAll / INVALIDATE_ALL de una caché
  markAllInvalidated()                 = managerCounter.incrementAndGet()                           // hueco, degradación, recuperación, INVALIDATE_ALL de `*`
```
Una colisión de *stripe* solo evita poblar L1: es segura. `invalidateAll` de una caché ya no anula los *tickets* de las demás (D-16).

**Pasarela de L2 (`L2Gateway`, interna; una por manager)**: toda operación del núcleo sobre `L2Store` pasa por `l2Gateway.call(operation, timeout) { … }`, que, en este orden: (1) consulta el cortacircuitos (§6.8); si rechaza, incrementa `l2ShortCircuited` y lanza `L2UnavailableException` **sin** contactar L2 ni emitir `L2Error`; (2) ejecuta el bloque bajo `withTimeout(timeout)` (`l2RequestTimeout` para `GET`/`SET`/`DELETE`; `invalidateAllTimeout` para `DELETE_BY_PREFIX`); (3) informa éxito o fallo al cortacircuitos; (4) ante excepción o *timeout*, emite `L2Error(operation, errorType)` y lanza `L2UnavailableException(cause = ThirdPartyFailure)` (D-36). Una `CancellationException` del llamador se relanza tal cual y no cuenta como fallo. `readL2OrMiss` y `writeL2` usan la pasarela:
- `readL2OrMiss(l2Key)`: `bytes = l2Gateway.call(GET) { l2Store.get(l2Key) }` → `Envelope.read(bytes, valueCodec.formatId, maxValueBytes, registeredCompressors, nowEpochMillis)` → `EnvelopeReadResult` (§7.2; `Valid` lleva `flags` y `compressorWireId`). Si la pasarela lanza: con `FAIL_OPEN` devuelve `Absent`; con `FAIL_CLOSED` relanza (INV-I8).
- `writeL2(l2Key, envelopeBytes, ttl, mode)`: devuelve `APPLIED` | `NOT_APPLIED` (`IF_ABSENT` encontró la clave) | `FAILED` (la pasarela lanzó; nunca propaga en la ruta de carga).

**Entradas de L1 (D-38)**: `localCache` guarda `L1Entry(value: Any, weight: Int)`, donde `value` es un `V` o el objeto interno `ABSENT` (ausencia, §6.7.1). Un acierto de L1 con `ABSENT` devuelve `null` e incrementa `negativeHits`.

**Lectura `get(key)` sin *loader***
```
encodedKey = keyCodec.encode(key); if (utf8Size(encodedKey) > MAX_KEY_BYTES) throw IllegalArgumentException("key exceeds MAX_KEY_BYTES")
entry = localCache.getIfPresent(encodedKey)
if (entry != null) { if (entry.value === ABSENT) { stats.negativeHits++; return null } else { stats.l1Hits++; return entry.value } }
ticket = tracker.issueTicket(cacheName, encodedKey)
readResult = readL2OrMiss(l2Key)
when (readResult):
  Valid    -> outcome = decodeOutcome(readResult)                 // Value(v) | Corrupt(reason) | Unsupported(reason): §6.7.2 y §7.2
              if (outcome !is Value) { emit(CodecError(outcome.reason)); stats.misses++; return null }   // sin loader no se escribe nada
                            decodedValue = outcome.value
              populateIfStillValid(encodedKey, key, decodedValue, min(l1Ttl, readResult.remaining), ticket); stats.l2Hits++; return decodedValue
  Negative -> populateAbsenceIfStillValid(encodedKey, min(l1Ttl, readResult.remaining), ticket); stats.negativeHits++; return null
  else     -> stats.misses++; return null                        // Absent, Expired, Corrupt, Unsupported: sin loader no se escribe nada
```

**Lectura `get(key, loader)`**
```
encodedKey = keyCodec.encode(key)                        // misma comprobación de MAX_KEY_BYTES
1. entry = localCache.getIfPresent(encodedKey); si existe: igual que en get(key) (ABSENT ⇒ null + negativeHits; si no, l1Hits.increment() /* LongAdder */ y devolver el valor)
2. sharedLoad = inFlightLoads.get(encodedKey) ?: run {
       newLoad = cacheScope.async(start = LAZY) { loadAndStore(encodedKey, key, loader) }     // sin contexto del llamador (D-11)
       existingLoad = inFlightLoads.putIfAbsent(encodedKey, newLoad)
       if (existingLoad == null) { newLoad.invokeOnCompletion { inFlightLoads.remove(encodedKey, newLoad) }; newLoad.start(); newLoad } else { newLoad.cancel(); existingLoad } }   // carrera perdida: el Deferred no iniciado se cancela para no dejar un hijo vivo en el SupervisorJob
   return sharedLoad.await()      // un fallo de timeout se mapea a LoaderTimeoutException dentro de loadAndStore
loadAndStore(encodedKey, key, loader):
  // El bloque de withTimeout produce el valor como última expresión; los `return` internos se leen como `yield`.
  return withTimeout(loadTimeout) {                      // único dueño del timeout; TimeoutCancellationException → LoaderTimeoutException
    entry = localCache.getIfPresent(encodedKey); if (entry != null) return (if (entry.value === ABSENT) null else entry.value)
    ticket = tracker.issueTicket(cacheName, encodedKey)                       // ANTES de leer L2
    readResult = readL2OrMiss(l2Key)                                          // INV-I8
    // readResult ∈ Valid | Negative | Absent | Expired | Corrupt | Unsupported   (§7.2, §6.7.1, §6.7.2)
    if (readResult is Valid):
        outcome = decodeOutcome(readResult)                                   // Value | Corrupt(reason) | Unsupported(reason)
        if (outcome is Value) { populateIfStillValid(encodedKey, key, outcome.value, min(l1Ttl, readResult.remaining), ticket); stats.l2Hits++; return outcome.value }
        emit(CodecError(outcome.reason))                                    // Corrupt o Unsupported
        if (outcome is Corrupt) readResult = Corrupt                         // Unsupported conserva su readResult: se escribe con IF_ABSENT (no se pisa)
    if (readResult is Negative): populateAbsenceIfStillValid(encodedKey, min(l1Ttl, readResult.remaining), ticket); stats.negativeHits++; return null   // §6.7.1: sin invocar al loader
    stats.misses++
    loadedValue = loader(key)
    if (loadedValue == null) return cacheAbsenceIfEnabled(encodedKey, ticket, readResult)   // §6.7.1 (sin negativeCacheTtl ⇒ no se cachea nada)
    encodedPayload = try { valueCodec.encode(loadedValue) }
                     catch (e: CodecException) { emit(CodecError(e.reason)); return loadedValue }            // UNSUPPORTED_SHAPE o ENCODE: se devuelve sin cachear (§6.4)
    if (encodedPayload.size > maxValueBytes) { emit(ValueRejected(...)); return loadedValue }
    if (!tracker.isTicketValid(ticket)) { emit(PopulateSkipped(TICKET_INVALID)); return loadedValue }    // no escribir L2 si ya llegó una invalidación
    effectiveL2Ttl = l2Ttl × (1 + randomSource.nextSymmetric(l2TtlJitterRatio))   // nextSymmetric(r) ∈ [-r, +r], uniforme
    writeMode = if (readResult is Expired || readResult is Corrupt) ALWAYS else IF_ABSENT   // Absent y Unsupported: IF_ABSENT; Unsupported no se pisa
    written = Envelope.write(expiresAt = wallClock.nowEpochMillis() + effectiveL2Ttl, codecBytes = encodedPayload, formatId = valueCodec.formatId, compressor = registeredCompressorOrNull, minCompressionSizeBytes = minCompressionSizeBytes, absent = false)   // §6.7.2: Written(bytes, compressed) | CompressionFailed(bytes)
    if (written is CompressionFailed) emit(CodecError(COMPRESSION_FAILED))
    envelopeBytes = written.bytes
    when (writeL2(l2Key, envelopeBytes, effectiveL2Ttl, writeMode)):
        APPLIED, FAILED -> populateIfStillValid(encodedKey, key, loadedValue, min(l1Ttl, effectiveL2Ttl), ticket)   // FAILED: L2 caído o cortocircuito; L1 sigue protegida por ticket y canal
        NOT_APPLIED     -> emit(PopulateSkipped(NOT_APPLIED))              // otro escritor ganó: se devuelve el valor cargado sin poblar L1
    return loadedValue
  }
populateIfStillValid(encodedKey, key, value, ttl, ticket):
    if (isChannelDegraded) { emit(PopulateSkipped(DEGRADED)); return }
    weight = if (weigher == null) 1 else try { weigher.weigh(key, value) } catch (e: Exception) { INVALID_WEIGHT_SENTINEL }
    if (weight < 0) { emit(PopulateSkipped(INVALID_WEIGHT)); return }
    localCache.put(encodedKey, L1Entry(value, weight), ttl)
    if (!tracker.isTicketValid(ticket) || isChannelDegraded) {                       // re-validar tras el put: correcto porque el mark precede al evict
        localCache.invalidate(encodedKey); emit(PopulateSkipped(if (isChannelDegraded) DEGRADED else TICKET_INVALID)) }
populateAbsenceIfStillValid(encodedKey, ttl, ticket): igual que populateIfStillValid con L1Entry(ABSENT, ABSENT_ENTRY_WEIGHT) y sin llamar al weigher
```
El `put` seguido de re-validación es correcto porque el receptor siempre hace `mark` y **después** `evict`: si el `mark` ocurre antes de la re-validación, la carga se invalida a sí misma; si ocurre después, el `evict` posterior elimina la entrada. Lo mismo para `isChannelDegraded` (se fija antes de `markAllInvalidated` y del vaciado).
**Limitación documentada (carrera cache-aside, G1a)**: tras un `invalidate` de otro nodo, una carga que ya consultó la fuente antes del commit puede escribir un valor viejo en L2 dentro de la latencia del pub/sub; el límite es `l2Ttl`. Se mitiga con `IF_ABSENT`, el *ticket* y el TTL, no se elimina (D-17).

**Escritura `put(key, value, ttl?)`** (D-5, INV-I2, §6.4)
```
if (ttl != null && (ttl <= 0 || ttl > l2Ttl)) throw IllegalArgumentException("ttl must be > 0 and <= l2Ttl")
encodedKey = keyCodec.encode(key)                                     // misma comprobación de MAX_KEY_BYTES
encodedPayload = valueCodec.encode(value)                             // CodecException (UNSUPPORTED_SHAPE, ENCODE) se propaga; no se escribe nada
if (encodedPayload.size > maxValueBytes) throw ValueTooLargeException
effectiveTtl = ttl ?: l2Ttl                                           // sin jitter: la escritura es explícita
try {
    evictLocally()                                                    // mark + localCache.invalidate ANTES de tocar L2: una cancelación durante el SET ya no deja el valor viejo
    failure = try { l2Gateway.call(SET, l2RequestTimeout) { l2Store.set(l2Key, Envelope.write(...), effectiveTtl, ALWAYS) }; null }
              catch (e: L2UnavailableException) { e }
    evictLocally()                                                    // tras el SET: las cargas locales que empiecen ahora leen el valor nuevo
    if (failure != null) {
        invalidationPublisher.enqueue(cacheName, effectiveSchemaVersion, encodedKey)   // sin esperar: un timeout de L2 es ambiguo (pudo aplicarse)
        if (writeFailurePolicy == FAIL_CLOSED) throw failure
        return                                                        // FAIL_OPEN: éxito; L2Error ya emitido por la pasarela
    }
    publishResult = invalidationPublisher.enqueue(cacheName, effectiveSchemaVersion, encodedKey).awaitUpTo(publishTimeout)
    if (publishResult is NotConfirmed) emit(InvalidationNotConfirmed(cacheName))       // la operación NO falla
} finally { withContext(NonCancellable) { evictLocally() } }        // cubre cargas locales concurrentes y la cancelación del llamador
```
`evictLocally()` = `tracker.markKeyInvalidated(cacheName, encodedKey)`, después `localCache.invalidate(encodedKey)` y después `inFlightLoads.remove(encodedKey)`. La carga en vuelo **no se cancela**: sus llamadores actuales la terminan (INV-I6); las lecturas posteriores crean una carga nueva y no se unen a la vieja (G4, AT-D14). La entrada de L1 de una carga posterior usa `min(l1Ttl, effectiveTtl)`.
**`invalidate(key)`**: el mismo esquema que `put` con `l2Gateway.call(DELETE, l2RequestTimeout) { l2Store.delete(l2Key) }` en lugar del `SET`, salvo que ante fallo **siempre** lanza (no depende de `writeFailurePolicy`, DM-30).
**`invalidateAll()`** (`@DelicateSmartCacheApi`; **O(keyspace)**, no atómica; operación administrativa):
```
try {
    tracker.markCacheInvalidated(cacheName); localCache.invalidateAll()
    invalidationPublisher.enqueueAll(cacheName, effectiveSchemaVersion)                     // aviso previo sin esperar: las demás instancias vacían L1 durante el SCAN
    failure = try { l2Gateway.call(DELETE_BY_PREFIX, invalidateAllTimeout) { l2Store.deleteByPrefix(cachePrefix) }; null } catch (e: L2UnavailableException) { e }
    tracker.markCacheInvalidated(cacheName); localCache.invalidateAll()
    publishResult = invalidationPublisher.enqueueAll(cacheName, effectiveSchemaVersion).awaitUpTo(publishTimeout)
    if (failure != null) throw failure
    if (publishResult is NotConfirmed) emit(InvalidationNotConfirmed(cacheName))
} finally { withContext(NonCancellable) { tracker.markCacheInvalidated(cacheName); localCache.invalidateAll() } }
```
`cachePrefix` = `keyPrefix:cacheName:effectiveSchemaVersion:` (termina en `:`; AD-04: `users` no borra `users2`). `invalidateAll` solo borra el prefijo de la `effectiveSchemaVersion` propia (cada versión desplegada debe ejecutarlo; documentado). **Fallo a mitad** (`deleteByPrefix` lanza o vence `invalidateAllTimeout` tras borrar parte de las claves, p. ej. un lote de `UNLINK` fallido en cluster): las claves ya borradas siguen borradas, las demás siguen en L2 hasta su TTL, la L1 local ya se vació, se publica igualmente el `INVALIDATE_ALL` final y la llamada lanza `L2UnavailableException`; la operación es idempotente y el llamador la repite. AD-04 comprueba que un fallo del puerto a mitad del bucle se propaga sin seguir paginando.

**Coordinador (un único actor)**: el actor es una corrutina que consume un `Channel` acotado (`COORDINATOR_QUEUE_CAPACITY`) con `receive()`; no se usa el builder `actor {}`. El `BusListener` solo hace `trySend(payload)`; si falla, activa el indicador atómico `coordinatorOverflow`, y el actor llama `onLossDetected(COORDINATOR_OVERFLOW)` antes de procesar el siguiente mensaje. El actor decodifica con `WireCodec.decode`: `Ignored(reason)` ⇒ `emit(MessageIgnored(reason, originId = null))` y no hace nada más. Todo el estado (`knownOrigins`, `lastOwnMessageSeenAt`, `lastOwnSequenceSeen`, `consecutiveOwnHeartbeats`, `currentEpisodeStartedAt`, `recentGapEpisodes`, `degradedReason`) se muta **solo** desde el actor; `isChannelDegraded` y `degradedReason` son `@Volatile` para los lectores.
```
onMessage(message):                                                  // solo desde el actor; message ya decodificado (Ok)
  if (abs(wallClock.nowEpochMillis() - message.sentAtEpochMillis) > MESSAGE_MAX_AGE_MILLIS):
      emit(MessageIgnored(STALE, message.originId)); return                                  // no avanza la secuencia (D-37)
  if (message.originId == ownOriginId):
      if (message.sequence > invalidationPublisher.lastAssignedSequence()):                   // este manager nunca emitió esa sequence
          emit(MessageIgnored(FORGED_OWN_ORIGIN, ownOriginId)); return                          // INV-I10: no refresca la prueba de vida
      if (lastOwnSequenceSeen != null && message.sequence <= lastOwnSequenceSeen):
          emit(MessageIgnored(DUPLICATE, ownOriginId)); return
      isBaseline = lastOwnSequenceSeen == null
      contiguous = !isBaseline && message.sequence == lastOwnSequenceSeen + 1
      if (!isBaseline && !contiguous) onGapDetected(ownOriginId)                 // un hueco propio implica pérdida de ajenos del mismo intervalo
      lastOwnSequenceSeen = message.sequence; lastOwnMessageSeenAt = monotonicClock.nowNanos()
      if (isChannelDegraded) {
        if (isBaseline || !contiguous) consecutiveOwnHeartbeats = 0      // línea base o hueco propio: reinicia y este mensaje no cuenta (AT-D07)
        else if (message.type == HEARTBEAT) registerOwnHeartbeat()      // latido contiguo: cuenta; invalidaciones propias contiguas no cuentan ni reinician
      }
      return                                                                                  // la invalidación local ya se aplicó en la escritura
  originState = knownOrigins[message.originId]
  if (originState != null):
      if (message.sequence <= originState.lastSequence) { emit(MessageIgnored(DUPLICATE, message.originId)); return }   // no refresca lastSeenAt
      if (message.sequence - originState.lastSequence > MAX_SEQUENCE_JUMP) { emit(MessageIgnored(SEQUENCE_JUMP, message.originId)); return }
      if (message.sequence - originState.lastSequence > 1) onGapDetected(message.originId)
  if (originState == null && knownOrigins.size >= MAX_KNOWN_ORIGINS) { emit(MessageIgnored(UNKNOWN_ORIGIN_LIMIT, message.originId)); return }   // tope de memoria frente a originId aleatorios (H-3)
  knownOrigins[message.originId] = OriginState(lastSequence = message.sequence, lastSeenAt = monotonicClock.nowNanos())   // se avanza también si el mensaje se ignora después
  if (message.type != HEARTBEAT && !(message.type == INVALIDATE_ALL && message.cacheName == ALL_CACHES) && message.cacheName !in registeredCaches):
      emit(MessageIgnored(UNKNOWN_CACHE, message.originId)); return                           // después de avanzar la secuencia
  when (message.type):
    INVALIDATE     -> for (encodedKey in message.keys):
                          tracker.markKeyInvalidated(message.cacheName, encodedKey); localCacheOf(message.cacheName).invalidate(encodedKey); inFlightLoads.remove(encodedKey)     // sin E/S; G4
                          if (message.schemaVersion != effectiveSchemaVersionOf(message.cacheName)) schemaSyncWorker.submit(message.cacheName, encodedKey)   // INV-I9
                      emit(InvalidationReceived(message.cacheName, message.keys.size, message.originId, INVALIDATE))
    INVALIDATE_ALL -> if (message.cacheName == ALL_CACHES) { tracker.markAllInvalidated(); flushAllLocalCaches() }
                      else { tracker.markCacheInvalidated(message.cacheName); localCacheOf(message.cacheName).invalidateAll() }
                      logger.info("invalidateAll received cache=<cacheName|*> origin=<originId>")                     // auditoría (§8.1)
                      emit(InvalidationReceived(message.cacheName, 0, message.originId, INVALIDATE_ALL))
    HEARTBEAT      -> Unit
schemaSyncWorker (cola acotada SCHEMA_SYNC_QUEUE_CAPACITY, una corrutina): por cada clave → l2Gateway.call(DELETE) { l2Store.delete(ownL2Key) } → tracker.markKeyInvalidated + localCache.invalidate;
    si el delete falla ⇒ (L2Error ya emitido por la pasarela) de todos modos mark + evict; si la cola se llena ⇒ se descarta la solicitud y se emite L2Error(operation = DELETE, errorType = "SchemaSyncQueueFull") (el TTL de L2 es el respaldo).
onGapDetected(originId): tracker.markAllInvalidated(); flushAllLocalCaches(); emit(SequenceGapDetected(originId)); stats.sequenceGaps++   // vaciar y anular tickets; el canal ya entrega de nuevo
    now = monotonicClock.nowNanos()
    if (currentEpisodeStartedAt == null || now - currentEpisodeStartedAt > gapEpisodeWindow):             // nuevo episodio (D-19)
        currentEpisodeStartedAt = now; recentGapEpisodes.add(now); stats.gapEpisodes++
        descartar de recentGapEpisodes los anteriores a now - gapWindow
        if (recentGapEpisodes.size >= gapEpisodesBeforeDegrading) onLossDetected(GAP_STORM)
    // si el hueco cae dentro del episodio en curso: se vacía L1 igualmente, pero no se cuenta otro episodio
onLossDetected(reason): if (isChannelDegraded) { degradedReason = reason; return }   // sin nueva transición: no cuenta en degradedTransitions
  isChannelDegraded = true; degradedReason = reason; tracker.markAllInvalidated(); flushAllLocalCaches(); if (reason == SILENCE) emit(ChannelSilenceDetected(silenceMillis)); emit(Degraded(reason)); consecutiveOwnHeartbeats = 0
registerOwnHeartbeat(): consecutiveOwnHeartbeats++; si consecutiveOwnHeartbeats ≥ RECOVERY_CONSECUTIVE_HEARTBEATS ⇒ onRecovered(). Solo se llama con un latido propio contiguo estando degradado (H-07; AT-D07).
onRecovered(): degradedReason = null; knownOrigins.clear() (los demás se re-basan con su siguiente mensaje); recentGapEpisodes.clear(); currentEpisodeStartedAt = null; tracker.markAllInvalidated(); flushAllLocalCaches(); isChannelDegraded = false; emit(Recovered)
watchdog (cada WATCHDOG_PERIOD = heartbeatInterval / WATCHDOG_DIVISOR, tiempo monotónico): if (!isChannelDegraded && monotonicClock.nowNanos() - lastOwnMessageSeenAt > heartbeatTimeout) onLossDetected(SILENCE)
   lastOwnMessageSeenAt se inicializa al instante de start()
purga (en cada tick del watchdog): knownOrigins con now - lastSeenAt > ORIGIN_RETENTION_FACTOR × heartbeatTimeout se eliminan
```
`gapEpisodeWindow` = `heartbeatInterval` × (1 + `HEARTBEAT_JITTER_RATIO`) (derivado; no configurable). `MESSAGE_MAX_AGE_MILLIS` = `ORIGIN_RETENTION_FACTOR` × `heartbeatTimeout` (75 s por defecto; derivado). El **primer** mensaje de un origen nuevo no puede compararse. `MAX_SEQUENCE_JUMP` tampoco protege esa línea base: un emisor legítimo con mucho tiempo activo puede tener una `sequence` alta, así que se acepta el primer mensaje. Un emisor comprometido puede fijar una línea base falsa; los mensajes legítimos posteriores se descartan como `DUPLICATE` hasta la purga, y la supresión queda acotada por `l1Ttl` (G1, G5). Residuo aceptado, documentado en R-44. Si se perdieron mensajes anteriores suyos, no se detectan (el respaldo es `l1Ttl`; limitación documentada). Un mensaje reenviado dentro de `MESSAGE_MAX_AGE_MILLIS` tras la purga o tras `onRecovered()` se acepta como nuevo; su efecto máximo es vaciar entradas de L1 (G5, §7.4).
Tiempo: `wallClock` (epoch: `expiresAt`, `sentAtEpochMillis` y su comprobación de edad) y `monotonicClock` (watchdog, retención, episodios, ticker de Caffeine); ambos se inyectan, igual que `randomSource` (§9.4).

**Emisión, *heartbeat* y arranque**
- `InvalidationPublisher` (INV-I5): `Channel` acotado de capacidad `PUBLISH_QUEUE_CAPACITY`; **una** corrutina toma solicitudes, agrupa claves **de la misma caché y `effectiveSchemaVersion`** hasta `MAX_KEYS_PER_INVALIDATION_MESSAGE` claves y `MAX_WIRE_MESSAGE_BYTES` bytes, asigna `sequence` (contador `AtomicLong` legible con `lastAssignedSequence()`), fija `sentAtEpochMillis = wallClock.nowEpochMillis()`, llama `invalidationBus.publish` bajo `withTimeout(publishTimeout)` y completa el resultado (`Confirmed` | `NotConfirmed`) de cada solicitante. `enqueue(cacheName, effectiveSchemaVersion, encodedKey)` encola un `INVALIDATE`; `enqueueAll(cacheName, effectiveSchemaVersion)` encola un `INVALIDATE_ALL` de esa caché; ambos devuelven `PublishTicket`. Si `publish` falla **no se reintenta con la misma `sequence`**: el siguiente mensaje (mínimo el *heartbeat*) revelará el hueco y los receptores vaciarán L1. **Desbordamiento** (la cola está llena al encolar): la corrutina emisora vacía la cola; cada solicitud descartada recibe `NotConfirmed`; por cada par (`cacheName`, `effectiveSchemaVersion`) distinto entre las descartadas se publica **un** `INVALIDATE_ALL` de esa caché (nunca `*`), antes de aceptar nuevas solicitudes; `invalidationPublishOverflows`++. Cada vaciado de la cola por desbordamiento es un episodio y suma 1 a `invalidationPublishOverflows`, con independencia de cuántas solicitudes se descarten en él (PLAN-DEFECT-020). Un *heartbeat* ya encolado no se vuelve a encolar.
- `HeartbeatEmitter` (cada instancia): tras el `start()` del bus, una corrutina del *scope* del manager encola un `HEARTBEAT` cada `heartbeatInterval × (1 + randomSource.nextSymmetric(HEARTBEAT_JITTER_RATIO))` con `sequence` consecutiva compartida con las invalidaciones; se detiene en `close()`. Un fallo se registra en `WARN` como máximo una vez por `heartbeatTimeout`. Coste: cada instancia recibe del orden de `N / heartbeatInterval` mensajes por segundo (R-9).
- **Arranque** (`start()`): suscribir (`bus.start`) → emitir *heartbeat* → esperar su *loopback* hasta `startTimeout`. Si no llega: arranca con `isChannelDegraded = true` (`STARTUP_UNCONFIRMED`) y reintenta cada `heartbeatInterval`; con `failOnBusUnavailable = true` lanza `L2UnavailableException("invalidation bus unavailable")`. El arranque confirmado pasa a `Healthy` de inmediato. El watchdog empieza a evaluar al terminar `start()`.

### 6.4 Semántica de fallo (única definición)
| Operación | L2 falla | Publicación no confirmada |
|---|---|---|
| `get` (lectura) | `FAIL_OPEN`: *miss* + `L2Error` (o cortocircuito sin evento, §6.8); invoca *loader*; tras la carga, la escritura en L2 da `FAILED` y L1 se puebla si el *ticket* sigue válido y el canal no está degradado. `FAIL_CLOSED`: lanza `L2UnavailableException` sin invocar al *loader* | n/a |
| `put` | `writeFailurePolicy` = `FAIL_CLOSED` (por defecto): lanza `L2UnavailableException`. `FAIL_OPEN`: éxito + evento `L2Error`. En ambos casos L1 local evictada y se encola la invalidación sin esperar | éxito + evento `InvalidationNotConfirmed` |
| `invalidate` / `invalidateAll` | **siempre lanza `L2UnavailableException`** (no depende de `writeFailurePolicy`), tras evictar L1 local y encolar la invalidación sin esperar | éxito + evento `InvalidationNotConfirmed` |
| Cortacircuitos abierto (§6.8) | igual que «L2 falla» en cada fila, sin contactar L2 y sin `L2Error` (cuenta `l2ShortCircuited`) | — |
| `put`, o carga, con un valor no representable en el formato (§5.4) o un fallo del códec al codificar | `put` lanza `CodecException(UNSUPPORTED_SHAPE \| ENCODE)` y no escribe nada. Carga: se devuelve el valor **sin cachear** y se emite `CodecError(UNSUPPORTED_SHAPE \| ENCODE)` | n/a |
| `CodecException` al decodificar L2 | *miss* + `CodecError(DECODE)` (el sobre corrupto se repara en la siguiente carga con `ALWAYS`) | n/a |

### 6.5 Por qué "vence" no necesita mensajes
El sobre trae `expiresAt`; L1 usa `min(l1Ttl, remanente)`, de modo que una entrada vencida en L2 también deja L1 sin tráfico de red (D-12). Depende de relojes razonablemente sincronizados (NTP); el error solo acorta o alarga L1 hasta `l1Ttl` (R-10).

### 6.6 Constantes con nombre (única fuente; el código las define en `SmartCacheDefaults` y `ProtocolConstants`)
| Constante | Valor |
|---|---|
| `DEFAULT_L1_MAXIMUM_ENTRIES` | 10_000 |
| `ABSENT_ENTRY_WEIGHT` | 1 |
| `DEFAULT_L2_FAILURES_TO_OPEN` / `DEFAULT_L2_CIRCUIT_OPEN_INITIAL` / `DEFAULT_L2_CIRCUIT_OPEN_MAX` | 5 / 1 s / 30 s |
| `L2_CIRCUIT_BACKOFF_MULTIPLIER` | 2 |
| `DEFAULT_INVALIDATE_ALL_TIMEOUT` | 10 min |
| `MAX_SEQUENCE_JUMP` | 100_000 |
| `MAX_KNOWN_ORIGINS` | 1_024 (orígenes ajenos en memoria; los nuevos por encima del tope se descartan con `MessageIgnored(UNKNOWN_ORIGIN_LIMIT)`) |
| `MAX_CONCURRENT_DECOMPRESSIONS` | 8 (descompresiones simultáneas; sin tope, N lecturas con tamaños declarados falsos agotan memoria) |
| `TRACKER_HASH_MULTIPLIER` | 31 |
| `INVALID_WEIGHT_SENTINEL` | -1 |
| `SCHEMA_SYNC_QUEUE_FULL_ERROR_TYPE` | "SchemaSyncQueueFull" |
| `WATCHDOG_PERIOD` | derivado: `heartbeatInterval` / `WATCHDOG_DIVISOR` (1,25 s por defecto) |
| `MESSAGE_MAX_AGE_MILLIS` | derivado: `ORIGIN_RETENTION_FACTOR` × `heartbeatTimeout` (75 000 ms por defecto) |
| `POLL_IDLE_DELAY_INITIAL` / `POLL_IDLE_DELAY_MAX` | 1 ms / 20 ms (espera del bucle de *polling* cuando no hay mensaje; se duplica hasta el máximo y vuelve al inicial al recibir uno) |
| `HAPPY_PATH_MAX_LINES_PRODUCTION` | 12 |
| `RED_TEST_TIMEOUT` | 10 s (timeout de `runTest` en pruebas RED; §9.3) |
| `VALKEY_VERSION_FOR_CI` | 9.2.1 (la medida en V-28; T-6.6 fija el SHA-256 del tarball fuente) |
| `DEFAULT_L1_TTL` / `DEFAULT_L2_TTL` | 30 s / 10 min |
| `DEFAULT_L2_TTL_JITTER_RATIO` | 0,10 |
| `DEFAULT_HEARTBEAT_INTERVAL` / `DEFAULT_HEARTBEAT_TIMEOUT` | 5 s / 15 s |
| `HEARTBEAT_JITTER_RATIO` | 0,20 |
| `HEARTBEAT_TIMEOUT_MIN_INTERVALS` | 2 |
| `WATCHDOG_DIVISOR` | 4 |
| `DEFAULT_PUBLISH_TIMEOUT` / `DEFAULT_L2_REQUEST_TIMEOUT` / `DEFAULT_LOAD_TIMEOUT` | 2 s / 1 s / 5 s |
| `DEFAULT_MAX_VALUE_BYTES` | 1_048_576 |
| `MAX_KEY_BYTES` | 1_024 |
| `TRACKER_STRIPE_COUNT` | 1_024 |
| `PUBLISH_QUEUE_CAPACITY` / `COORDINATOR_QUEUE_CAPACITY` / `SCHEMA_SYNC_QUEUE_CAPACITY` | 10_000 / 10_000 / 1_000 |
| `MAX_KEYS_PER_INVALIDATION_MESSAGE` / `MAX_WIRE_MESSAGE_BYTES` | 100 / 32_768 |
| `SCAN_BATCH_SIZE` | 500 |
| `ORIGIN_RETENTION_FACTOR` | 5 |
| `RECOVERY_CONSECUTIVE_HEARTBEATS` | 2 |
| `DEFAULT_GAP_EPISODES_BEFORE_DEGRADING` / `DEFAULT_GAP_WINDOW` | 3 / 60 s |
| `POLL_ERROR_BACKOFF_INITIAL` / `POLL_ERROR_BACKOFF_MAX` | 200 ms / 5 s |
| `POLL_BACKLOG_WARN_THRESHOLD` | 10_000 |
| `ENVELOPE_MAGIC_BYTE` / `ENVELOPE_FORMAT_VERSION` / `ENVELOPE_HEADER_BYTES` | 0x53 / 1 / 13 |
| `SUPPORTED_PROTOCOL_VERSIONS` | {1} |
| `ALL_CACHES` (valor de `cacheName` en mensajes globales) | `*` |
| `HAPPY_PATH_MAX_LINES_KOTLIN` / `HAPPY_PATH_MAX_LINES_JAVA` | 10 / 14 |
| `GLIDE_BOUNDARY_MAX_LINES` | 200 |
| `CLASS_FILE_MAJOR_JAVA_11` / `CLASS_FILE_MAJOR_JAVA_17` | 55 / 61 |
| `FLAKY_CHECK_RUNS` | 200 |
| `KOVER_MIN_LINE_PERCENT` | 90 |
| `KOVER_MIN_BRANCH_PERCENT`, `CORE_JAR_MAX_BYTES`, `JAR_BUDGET_MARGIN` | se fijan en T-9.5 (margen provisional 1,10) |
| `DEFAULT_SCHEMA_VERSION` | "1" |
| `DEFAULT_MIN_COMPRESSION_SIZE_BYTES` | 1_024 |
| `COMPRESSION_MIN_GAIN_RATIO` | 0,95 (el comprimido se usa solo si `comprimido ≤ 0,95 × original`) |
| `COMPRESSOR_WIRE_ID_NONE` / `COMPRESSOR_WIRE_ID_LZ4` / `COMPRESSOR_WIRE_ID_ZSTD_RESERVED` / `CUSTOM_WIRE_ID_MIN` | 0 / 1 / 2 / 3 |
| `PROFILE_NEGATIVE_CACHE_TTL` | nulo (no guardar nulos por defecto, DM-33) |
| `ENVELOPE_FLAG_COMPRESSED` / `ENVELOPE_FLAG_ABSENT` | 0x01 / 0x02 |
| `ENVELOPE_JSON_FIRST_BYTE` | 0x7B (`{`) |
| `MAX_JSON_DEPTH` | 64 |
| `MAX_UVARINT_BYTES` | 5 (el tamaño original comprimido es un `uvarint` de como máximo 5 bytes y valor ≤ `Int.MAX_VALUE`; si no ⇒ `Corrupt`) |
| `ENVELOPE_OVERHEAD_MAX_BYTES` | 256 |
| `WireFormats.OPAQUE` / `JSON` / `PROTOBUF` / `CUSTOM_MIN` | 0 / 1 / 2 / 3 |
| `DEFAULT_START_TIMEOUT` (valor por defecto de `startTimeout`) | 10 s |
| `TEST_RANDOM_SEED` | 42 |
| `M4_ALLOWED_EXTERNAL_TYPES_BY_MODULE` | tabla de §4.2 (DM-16) |
| `MIN_VERSION_JACKSON2` / `MIN_VERSION_JACKSON3` / `MIN_VERSION_OTEL_API` | 2.21 / 3.1 / 1.40 (DM-13) |
| `CORE_JAR_MAX_BYTES_MECHANISM_TEST` | 1_048_576 (solo para probar el mecanismo de AT-M08; no es el límite real) |
| Motivos de enumeraciones | `MessageIgnored.reason` ∈ {`FUTURE_VERSION`, `MALFORMED`, `UNKNOWN_CACHE`, `UNKNOWN_ORIGIN_LIMIT`, `STALE`, `DUPLICATE`, `SEQUENCE_JUMP`, `FORGED_OWN_ORIGIN`}; `CodecError.reason` ∈ {`MAGIC`, `VERSION`, `FLAGS`, `TRUNCATED`, `SIZE`, `DECODE`, `ENCODE`, `FORMAT_MISMATCH`, `COMPRESSION_UNAVAILABLE`, `COMPRESSION_FAILED`, `UNSUPPORTED_SHAPE`, `TOO_DEEP`}; `PopulateSkipped.reason` ∈ {`TICKET_INVALID`, `DEGRADED`, `NOT_APPLIED`, `INVALID_WEIGHT`}; `L2Error.operation` ∈ {`GET`, `SET`, `DELETE`, `DELETE_BY_PREFIX`} (el bus no emite `L2Error`: sus fallos se reportan como `InvalidationNotConfirmed` o `L2UnavailableException`); `DegradedReason` ∈ {`GAP_STORM`, `SILENCE`, `STARTUP_UNCONFIRMED`, `COORDINATOR_OVERFLOW`} |
| `THIRD_PARTY_OWNER_BY_GROUP`, `ALLOWED_CORE_TRANSITIVE_COORDINATES` | tablas en `build-logic` (T-0.8a) |

---

## 6.7 Extensiones: caché de ausencias, compresión, calibración y modo TTL_ONLY (normativo)

**6.7.1 Ausencias (DM-24, D-28).** Solo si `negativeCacheTtl` ≠ nulo.
- `cacheAbsenceIfEnabled(encodedKey, ticket, readResult)`, tras `loader(key) == null` en `loadAndStore`: sin `negativeCacheTtl` devuelve `null` sin escribir nada. Con `negativeCacheTtl`: si `tracker.isTicketValid(ticket)`, escribe en L2 un sobre `ABSENT` (binario siempre: payload vacío, `compressorWireId = 0`, `formatId` del códec) con `expiresAt = now + negativeCacheTtl`, **sin jitter**, modo `ALWAYS` si `readResult` es `Expired` o `Corrupt` e `IF_ABSENT` en otro caso; si la escritura da `APPLIED` o `FAILED`, llama a `populateAbsenceIfStillValid(encodedKey, min(l1Ttl, negativeCacheTtl), ticket)`; si da `NOT_APPLIED`, emite `PopulateSkipped(NOT_APPLIED)`; incrementa `negativeCachedWrites` solo con `APPLIED`; devuelve `null`. Si el *loader* lanza, no se escribe ausencia.
- Lectura: un sobre `ABSENT` válido (no vencido) produce `Negative`. `get(key)` y `get(key, loader)` devuelven `null` **sin invocar** al *loader*, pueblan L1 con la ausencia (`L1Entry(ABSENT, ABSENT_ENTRY_WEIGHT)`, TTL `min(l1Ttl, remanente)`, D-38) e incrementan `negativeHits`. Un acierto posterior de L1 sobre esa ausencia también devuelve `null` e incrementa `negativeHits`. Un `ABSENT` vencido produce `Expired`.
- `put` sustituye una ausencia (escritura `ALWAYS`). `invalidate` y `invalidateAll` la eliminan como a cualquier entrada.
- **Límite documentado (extensión de G1a)**: una carga que leyó "ausente" antes de un commit, y escribe la ausencia después de que otro nodo haya invalidado, deja "no existe" durante como máximo `negativeCacheTtl` (siempre ≤ `l2Ttl`). Va en el README (T-10.1) y en `docs/consistency.md` (T-10.2).
- Valor por defecto: desactivada. `negativeCacheTtl` debe cumplir `0 < ttl ≤ l2Ttl`.

**6.7.2 Compresión y tamaño (DM-22, D-27).** Escritura (`put` y `loadAndStore`):
```
bytes = valueCodec.encode(value)                              // encodeNanosTotal
if bytes.size > maxValueBytes: put ⇒ ValueTooLargeException; carga ⇒ ValueRejected (sin cachear)
if compressor != null && bytes.size >= minCompressionSizeBytes:
    compressed = compressor.compress(bytes)                   // compressNanosTotal; si lanza ⇒ CodecError(COMPRESSION_FAILED) y se escribe sin comprimir
    if compressed.size <= COMPRESSION_MIN_GAIN_RATIO × bytes.size:
        payload = uvarint(bytes.size) + compressed; flags |= COMPRESSED; compressorWireId = compressor.wireId; compressedWrites++   // el tamaño original va en el payload (V-29)
    else: payload = bytes; compressorWireId = 0; uncompressedWrites++
else: payload = bytes; compressorWireId = 0
```
Lectura (`Valid`):
```
if flags.COMPRESSED:
    c = registeredCompressors[compressorWireId]
    if c == null ⇒ resultado Unsupported (CodecError(COMPRESSION_UNAVAILABLE); no se pisa: IF_ABSENT)
    originalSize = readUvarint(payload)                       // > MAX_UVARINT_BYTES bytes, truncado, > Int.MAX_VALUE o 0 ⇒ CodecError(TRUNCATED) ⇒ Corrupt
    if (originalSize > maxValueBytes): CodecError(SIZE) ⇒ Corrupt; no se descomprime ni se reserva nada (AT-Z08)
    payload = c.decompress(payload[afterVarint..], originalSize)   // decompressNanosTotal; si lanza o la salida no mide originalSize ⇒ CodecError(COMPRESSION_FAILED) ⇒ Corrupt
if formatId == WireFormats.JSON: comprobar profundidad ≤ MAX_JSON_DEPTH sobre payload (§7.2 b) ⇒ si no, CodecError(TOO_DEEP) ⇒ Corrupt
value = valueCodec.decode(payload)                            // decodeNanosTotal
```
Un *payload* pequeño que declara `originalSize` grande (≤ `maxValueBytes`) obliga a reservar hasta `maxValueBytes` por lectura: es el coste máximo aceptado por diseño (16 MiB con `LARGE_PAYLOADS`), acotado por la concurrencia de lecturas de L2 y documentado en `docs/operations.md`.
Reglas de forma: `COMPRESSED` ⇔ `compressorWireId ≠ 0`; `ABSENT` ⇒ `compressorWireId = 0` y payload vacío. Si no se cumplen ⇒ `Corrupt`. Un lector sin el compresor ve `Unsupported`, nunca un valor erróneo.

**6.7.3 Regla de calibración del umbral (fija; la ejecuta T-9.5).** El testkit trae un corpus con cinco tamaños (256 B, 1 KiB, 4 KiB, 16 KiB, 256 KiB) y tres tipos de contenido (JSON de DTO, texto, binario aleatorio). Para el compresor LZ4 (único en 0.1.0), `minCompressionSizeBytes` es el menor tamaño cuya **mediana** de `comprimido/original` es ≤ 0,95 en los tres tipos. El resultado y el comando exacto van en ADR-021. Los valores de los perfiles se sustituyen solo si la regla da otro valor.

**6.7.4 Modo `TTL_ONLY` (DM-25, D-30).**
- `ttlOnlyCacheManager(l2Store, keyPrefix) { … }` (Java: `SmartCacheManagers.ttlOnlyBuilder(l2Store, keyPrefix)`) crea el manager en `TTL_ONLY`: no crea bus, no arranca coordinador, heartbeat ni *watchdog*; `health` es siempre `Healthy`. El archivo de configuración es la única forma pública de obtener este modo (D-40, DM-44). En `TTL_ONLY` `put`, `invalidate` e `invalidateAll` usan un `NoOpInvalidationPublisher` (no asigna `sequence`, no publica y devuelve `Confirmed`), de modo que el pseudocódigo de §6.3 es el mismo en ambos modos. Al arrancar registra en INFO `smart-cache started in TTL_ONLY mode: other instances may serve stale L1 entries up to l1Ttl`.
- Lecturas, escrituras e `invalidate` locales se comportan como en `PUBSUB`, pero no se publica nada. Otras instancias sirven su L1 como máximo `l1Ttl`. `invalidateAll` afecta solo a L2 y a la L1 local.
- No se emite ningún evento de canal (`InvalidationSent`, `InvalidationReceived`, `InvalidationNotConfirmed`, `SequenceGapDetected`, `ChannelSilenceDetected`, `Degraded`, `Recovered`).

**6.7.5 Registro de compresores (fail-fast).** Los compresores se registran desde el archivo (`compressors.<wireId>`, DM-44); el registro aplica las reglas de wireId de §5.4 y la unicidad. Un `cache(...)` que referencia un compresor no registrado lanza `IllegalStateException` antes de devolver la caché. `Lz4.compressor()` registra un WARN una sola vez por proceso si la implementación activa no es JNI (V-29: en Alpine cae en silencio a Java): `"lz4 native library unavailable: using pure-Java implementation"`.

## 6.8 Cortacircuitos de L2 (normativo; DM-39, D-35)
Un cortacircuitos por manager, dentro de `L2Gateway` (§6.3), con estados `CLOSED`, `OPEN` y `HALF_OPEN`. Solo lo muta una sección crítica corta (`synchronized` o `AtomicReference` con CAS; T-5.9 elige y lo documenta en el KDoc interno). Reloj: `monotonicClock`.
```
estado inicial: CLOSED; consecutiveFailures = 0; openDuration = l2CircuitOpenInitial
antes de cada operación:
  CLOSED    -> permitir
  OPEN      -> si now - openedAt >= openDuration: estado = HALF_OPEN; probeInFlight = true; permitir (esta operación es la sonda)
               si no: rechazar (cortocircuito)
  HALF_OPEN -> rechazar (ya hay una sonda en vuelo)
al terminar una operación permitida:
  éxito: consecutiveFailures = 0; si estado == HALF_OPEN: estado = CLOSED; openDuration = l2CircuitOpenInitial; emit(L2CircuitClosed)
  fallo (excepción o timeout; no cuentan CancellationException del llamador, CodecException ni IF_ABSENT no aplicado):
         si estado == HALF_OPEN: openDuration = min(openDuration × L2_CIRCUIT_BACKOFF_MULTIPLIER, l2CircuitOpenMax); estado = OPEN; openedAt = now; emit(L2CircuitOpened(openDuration)); l2CircuitOpenTransitions++
         si no: consecutiveFailures++; si consecutiveFailures >= l2FailuresToOpen: estado = OPEN; openedAt = now; emit(L2CircuitOpened(openDuration)); l2CircuitOpenTransitions++
onAbandoned (la operación era la sonda y termina por cancelación del llamador o por el `finally` de `L2Gateway`, §6.3): si estado == HALF_OPEN: estado = OPEN; openedAt = now; openDuration sin cambios. No cuenta como éxito ni como fallo, así que el circuito no queda bloqueado: tras `openDuration` la siguiente operación es la nueva sonda.
```
Efectos: con el cortacircuitos abierto, cada operación falla de inmediato con `L2UnavailableException("L2 circuit open")` y sigue la semántica de §6.4 (lecturas `FAIL_OPEN` ⇒ *loader*; `put`/`invalidate` según su política). No afecta al bus ni a la salud del canal (`ManagerHealth`); se observa con `ManagerStats.l2CircuitOpen` y la métrica `smartcache.l2.circuit.open`. La sonda es cualquier operación real de un llamador (no hay sonda sintética).

## 7. Formatos de intercambio

### 7.1 Clave en L2 y canal
`{keyPrefix}:{cacheName}:{effectiveSchemaVersion}:{encodedKey}` (separador `:`; ni `keyPrefix`, ni `cacheName`, ni `schemaVersion` admiten `:` ni comodines). `effectiveSchemaVersion` = `{schemaVersion}~f{formatId}c{compressorWireId}` (D-34; p. ej. `1~f1c0` para Jackson sin compresión, `1~f2c1` para Protobuf con LZ4); `~` no está en el alfabeto de `schemaVersion`, así que no hay colisiones, y no es comodín de `SCAN`. Sin *hash tags*. Canal: `{keyPrefix}:inv`.

### 7.2 Sobre de valor (big-endian)
```
byte[0]       ENVELOPE_MAGIC_BYTE (0x53)
byte[1]       ENVELOPE_FORMAT_VERSION (1)
byte[2]       flags: bit0 ENVELOPE_FLAG_COMPRESSED (0x01), bit1 ENVELOPE_FLAG_ABSENT (0x02); bits 2..7 reservados: cualquiera activo ⇒ resultado Unsupported
byte[3..10]   expiresAtEpochMillis (int64); 0 = sin expiración lógica (remainingTime = Duration.INFINITE)
byte[11]      compressorWireId (0 = sin compresión; 1 = LZ4; 2 = reservado ZSTD; 3..255 = compresores propios)
byte[12]      formatId (0 = OPAQUE; 1 = JSON; 2 = PROTOBUF; 3..255 = formato propio; D-33)
byte[13..]    payload (salida del códec, comprimida si COMPRESSED); vacío si ABSENT
```
(El formato 1 nunca se ha publicado: su definición la fija este plan y no hay versiones anteriores que respetar.)

**Elección del sobre al escribir**: JSON si y solo si `valueCodec.formatId == WireFormats.JSON`, el valor no se comprime y no es una ausencia; binario en cualquier otro caso (las ausencias usan siempre el binario).

**Envelope JSON (DM-29, D-31), forma exacta.** Bytes UTF-8 sin espacios ni saltos de línea: `{"f":1,"e":<E>,"v":<P>}`, donde `<E>` es `expiresAtEpochMillis` en decimal sin signo ni ceros a la izquierda (`0` = sin expiración) y `<P>` son exactamente los bytes devueltos por `valueCodec.encode`. El escritor concatena; no re-serializa. El lector (sin parser JSON, M-2): comprueba el prefijo literal `{"f":`, lee dígitos hasta `,`, comprueba `"e":`, lee dígitos hasta `,`, comprueba `"v":`, toma como `<P>` los bytes desde ahí hasta el penúltimo y exige que el último byte sea `}`. Cualquier desviación (otro orden, espacios, campos extra, `f` no numérico, número con más de 19 dígitos) ⇒ `Corrupt` (`CodecError(MAGIC)`). `f` distinto de `valueCodec.formatId` ⇒ `Unsupported` (`CodecError(FORMAT_MISMATCH)`). El primer byte decide el sobre: `0x53` binario, `0x7B` JSON, cualquier otro ⇒ `Corrupt`.

**Lectura de bytes no confiables (DM-37).** L2 se trata como entrada no confiable. Antes de decodificar, el lector: (a) rechaza si `bytes.size > maxValueBytes + ENVELOPE_OVERHEAD_MAX_BYTES` ⇒ `Corrupt` (`CodecError(SIZE)`), sin llamar al códec; (b) si `formatId == WireFormats.JSON`, recorre el payload una vez y rechaza si la profundidad de `{`/`[` supera `MAX_JSON_DEPTH` ⇒ `CodecError(TOO_DEEP)` tratado como `Corrupt`. El escáner de (b) lleva un estado «dentro de cadena» que se activa con `"` y se desactiva con el siguiente `"` no escapado (una `\` escapa exactamente el byte siguiente); fuera de cadena, `{` y `[` suman 1 y `}` y `]` restan 1; una profundidad negativa o una cadena sin cerrar ⇒ `Corrupt`. La regla (b) se aplica tras descomprimir. Verificado el 2026-11-28: `Json.parseToJsonElement` lanza `StackOverflowError` con 10 000 niveles (20 KB); el límite de tamaño por sí solo no basta. Los payloads PROTOBUF quedan protegidos por el rechazo de tipos recursivos al construir la caché (§5.4).
Un sobre binario cuyo `formatId` difiere de `valueCodec.formatId` ⇒ `Unsupported` (`CodecError(FORMAT_MISMATCH)`). Con D-34 esto solo ocurre con datos manipulados o un códec propio mal declarado.

Resultados de lectura: `Valid`, `Absent` (sin sobre), `Negative` (sobre `ABSENT` válido, §6.7.1), `Expired` (`expiresAt` pasado), `Corrupt` (magic erróneo, truncado, forma inconsistente, tamaño excedido, profundidad excedida, payload > `maxValueBytes` tras descomprimir), `Unsupported` (versión, flags o `compressorWireId` futuros o no registrados, o `formatId` distinto). `Corrupt` y `Expired` se **reparan** en la siguiente carga (`ALWAYS`); `Unsupported` **no** se pisa (despliegue gradual).

### 7.3 Mensaje de bus (UTF-8, campos separados por `\t`)
```
1 \t <TYPE> \t <originId UUID> \t <sequence> \t <sentAtEpochMillis> \t <cacheName | *> \t <effectiveSchemaVersion | vacío> \t <base64url sin relleno (encodedKey)>,…
TYPE ∈ INVALIDATE | INVALIDATE_ALL | HEARTBEAT      (HEARTBEAT e INVALIDATE_ALL: lista de claves vacía; HEARTBEAT: cacheName `*` y versión vacía)
```
**Gramática estricta (`WireCodec.decode`)**: exactamente 8 campos (7 tabuladores); versión = `1` (otra versión numérica ⇒ `Ignored(FUTURE_VERSION)`); `TYPE` uno de los tres literales; `originId` UUID canónico de 36 caracteres en minúsculas; `sequence` decimal sin signo, 1..`Long.MAX_VALUE`, sin ceros a la izquierda; `sentAtEpochMillis` decimal sin signo ≤ `Long.MAX_VALUE`; `cacheName` `*` o `[A-Za-z0-9_.-]{1,64}`; versión vacía solo en `HEARTBEAT` y en `INVALIDATE_ALL` de `*`; claves: lista separada por `,`, vacía en `HEARTBEAT`/`INVALIDATE_ALL`, 1..`MAX_KEYS_PER_INVALIDATION_MESSAGE` en `INVALIDATE`, cada una base64url sin relleno válida y que decodifica a ≤ `MAX_KEY_BYTES` bytes UTF-8 válidos; mensaje total ≤ `MAX_WIRE_MESSAGE_BYTES`; UTF-8 válido. Cualquier otra cosa ⇒ `Ignored(MALFORMED)`. `decode` nunca lanza. El campo 7 cumple `[A-Za-z0-9_.-]{1,32}~f[0-9]{1,3}c[0-9]{1,3}` (vacío solo donde se indica); en otro caso `Ignored(MALFORMED)`. El adaptador `ValkeyInvalidationBus` descarta antes de entregar cualquier payload de más de `MAX_WIRE_MESSAGE_BYTES` (`MessageIgnored(MALFORMED)`), y el `BusListener` del núcleo repite la comprobación: un payload grande nunca ocupa la cola del coordinador.
**Confianza en el canal (DM-36, D-37)**: en 0.1.0 los mensajes no llevan firma. Las comprobaciones de D-37 (`STALE`, `SEQUENCE_JUMP`, `DUPLICATE`, `FORGED_OWN_ORIGIN`) hacen visibles las manipulaciones y acotan su efecto (G5), pero no las impiden. **Mitigación obligatoria** documentada en `docs/operations.md` (T-10.2): ACL de Valkey por servicio que limite `PUBLISH` y `SUBSCRIBE` sobre `{keyPrefix}:inv` y el acceso a claves `{keyPrefix}:*` (§7.4). La firma HMAC queda fuera de 0.1.0 y va a `docs/ideas.md`; la introducirá una versión de protocolo 2.
La versión de protocolo va primero. `originId` = UUID aleatorio por manager. Una versión vacía no colisiona con ninguna versión válida (mínimo 1 carácter).

### 7.4 Modelo de amenazas (normativo para la documentación; T-10.2 lo copia en `docs/operations.md`)
| Actor | Qué puede hacer en 0.1.0 | Qué garantiza la librería | Control que debe poner el operador | Riesgo |
|---|---|---|---|---|
| Observador de red | Leer claves, valores y mensajes en tránsito | TLS obligatorio por defecto en el archivo (DM-20, DM-44) | No usar `valkey.insecureForLocalDevelopment=true` fuera de desarrollo (el WARN informa y no bloquea, §5.6); con `fromClients`, activar TLS en GLIDE | R-59 |
| Cliente sin credenciales | Nada si Valkey exige autenticación | Credenciales obligatorias en el *builder* | Desactivar el usuario `default` o protegerlo | R-59 |
| Cliente autenticado de **otra** aplicación | Leer/escribir claves y publicar en el canal si la ACL lo permite | `keyPrefix` obligatorio y distinto por aplicación (D-39) | ACL por servicio: `~{keyPrefix}:*` y `&{keyPrefix}:inv`, solo los comandos de la plantilla de `operations.md` | R-55 |
| Servicio autorizado comprometido | Envenenar valores de L2 (servidos como verdad); publicar mensajes falsos (vaciar L1, suprimir invalidaciones de un origen ≤ `MESSAGE_MAX_AGE_MILLIS`); agotar `MAX_KNOWN_ORIGINS` con `originId` aleatorios: los orígenes legítimos nuevos se descartan como `UNKNOWN_ORIGIN_LIMIT` hasta la purga (disponibilidad, acotada por `l1Ttl`) | L2 nunca provoca deserialización polimórfica ni nativa (AT-S01/S02); tamaño y profundidad acotados; mensajes sospechosos visibles (D-37); L1 acotada por `l1Ttl` (G1) | Rotar credenciales; vigilar `smartcache.messages.ignored` (alertar sobre `UNKNOWN_ORIGIN_LIMIT`) y `smartcache.codec.errors` | R-53, R-44, R-62 |
| Proceso local con acceso a su memoria (volcado, depurador) | Leer la contraseña mientras está en memoria; con GLIDE, la copia `String` que crea el adaptador no se puede borrar | Copia defensiva del `CharArray` del llamador y borrado de la copia propia (ADR-030) | Restringir el acceso al proceso; rotar la contraseña si hay sospecha | R-63 |
| Nodo Valkey comprometido u operador con acceso a disco/copias | Leer todo (memoria, RDB/AOF, réplicas, copias) | Ninguna (sin cifrado de valores, §1.3) | Cifrado de disco; desactivar RDB/AOF si Valkey es solo caché; no cachear datos que no puedan estar en claro | R-56 |
| Quien controla un reloj de instancia | Desfase > `MESSAGE_MAX_AGE_MILLIS`: sus mensajes se descartan como `STALE` | Descarte visible | NTP en todas las instancias | R-58 |
| Usuario local o proceso vecino en el mismo host | Sustituir una biblioteca nativa (GLIDE, lz4-java) en el directorio de extracción `java.io.tmpdir` | Nada sobre el sistema de archivos | Directorio temporal privado (`-Djava.io.tmpdir` con permisos 0700), no compartido | R-60 |
| Atacante de la cadena de suministro o de un PR | Introducir una dependencia o un binario alterados | Verificación SHA-256/PGP de dependencias (AT-OS13) y de la procedencia de los artefactos (D-41) | Revisar cambios a `verification-metadata.xml` y a los workflows (AT-OS09) | R-57 |
| Consumidor que controla las claves de caché (p. ej. entrada del usuario final) | Claves de tamaño máximo, alta cardinalidad o colisiones de `KeyCodec` | Tope `MAX_KEY_BYTES`; el espacio de claves queda acotado por `maximumEntries`/`maximumWeight` | Validar o limitar la entrada antes de usarla como clave; dimensionar L1 y L2 | R-55 |
| Proxy o autoridad de certificación intermedia (`fromClients` con CA propia) | Interceptar TLS si la CA se compromete | Ninguna: la librería no valida la configuración de clientes externos | Gestión de la CA fuera de smart-cache; rotación de certificados (V-31) | R-59 |
| Origen de datos (*loader*) comprometido | Valores envenenados que la caché sirve como verdad | Ninguna (fuera de alcance, §1.3) | Validación en la fuente; la caché es transparente y no la sustituye | R-53 |
| Tráfico entre nodos de Valkey (replicación y bus de cluster) sin TLS | Leer o alterar replicación si la red interna no es confiable | TLS solo en el cliente (DM-20) | Activar `tls-replication` y `tls-cluster` en el servidor (`operations.md` §2) | R-59 |

---

## 8. Observabilidad (0.1.0)

### 8.1 Núcleo
`CacheEvent`, `CacheStats` y `ManagerStats` según §5.6; sin dependencia de ningún estándar de métricas. El logging pasa por la interfaz interna `SmartCacheLogger` (permite comprobar la privacidad). **Registros de auditoría** (INFO, sin claves ni valores): el arranque del manager (`keyPrefix`, `originId`, `instanceLabel`), el modo `TTL_ONLY`, cada `INVALIDATE_ALL` recibido (`cacheName` y `originId` emisor), cada transición `Degraded`/`Recovered` (motivo) y cada apertura o cierre del cortacircuitos. Con esos registros, el `originId` de un mensaje se asocia a una instancia concreta.

### 8.2 Catálogo único (objeto `MetricCatalog` en el núcleo; **normativo**: ADR-003 registra estos nombres y solo puede cambiarlos con su propio ADR)
Todas las métricas llevan el atributo `smartcache.key_prefix` = `keyPrefix` del manager (distingue managers del mismo proceso). Ninguna lleva claves, valores ni `originId`.
| Métrica | Tipo | Unidad | Atributos | Fuente |
|---|---|---|---|---|
| `smartcache.requests` | contador | `{request}` | `cache.name`, `layer` = l1\|l2, `result` = hit\|miss\|negative_hit | `l1Hits`, `l2Hits`, `misses`, `negativeHits` |
| `smartcache.invalidations` | contador | `{invalidation}` | `cache.name`, `direction` = sent\|received\|not_confirmed | `invalidationsSent`, `invalidationsReceived`, `invalidationsNotConfirmed` |
| `smartcache.l2.errors` | contador | `{error}` | `cache.name` (el desglose por operación queda en el evento `L2Error`) | `l2Errors` |
| `smartcache.l2.circuit.open` | *gauge* 0/1 | `1` | — | `l2CircuitOpen` |
| `smartcache.l2.short_circuited` | contador | `{operation}` | — | `l2ShortCircuited` |
| `smartcache.load.duration` | tiempo | `s` | `cache.name`, `outcome` = success\|failure\|timeout | `loadDurationNanosTotal` y recuentos |
| `smartcache.degraded` | *gauge* 0/1 | `1` | `reason` = none\|gap_storm\|silence\|startup_unconfirmed\|coordinator_overflow | `health` |
| `smartcache.invalidation.gaps` | contador | `{gap}` | `reason` = sequence\|silence | `sequenceGaps`, `silenceDetections` |
| `smartcache.messages.ignored` | contador | `{message}` | `reason` = future_version\|malformed\|unknown_cache\|stale\|duplicate\|sequence_jump\|forged_own_origin | `messagesIgnoredByReason` |
| `smartcache.codec.errors` | contador | `{error}` | `cache.name`, `reason` (valores de `CodecError.reason` en minúsculas) | `codecErrorsByReason` |
| `smartcache.populate.skipped` | contador | `{populate}` | `cache.name`, `reason` = ticket_invalid\|degraded\|not_applied\|invalid_weight | `populatesSkippedByReason` |
| `smartcache.values.rejected` | contador | `{value}` | `cache.name` | `valuesRejected` |
| `smartcache.codec.time` | contador | `s` | `cache.name`, `operation` = encode\|decode\|compress\|decompress | `*NanosTotal` (DM-26) |
| `smartcache.compression.writes` | contador | `{write}` | `cache.name`, `compressed` = true\|false | `compressedWrites`, `uncompressedWrites` |
| `smartcache.compression.saved` | contador | `By` | `cache.name` | `compressionSavedBytesTotal` |
| `smartcache.negative.writes` | contador | `{write}` | `cache.name` | `negativeCachedWrites` |
| `smartcache.queue.depth` | *gauge* | `{item}` | `queue` = publish\|coordinator\|schema_sync | `*QueueDepth` |
| `smartcache.publish.overflows` | contador | `{overflow}` | — | `invalidationPublishOverflows` |

`MetricCatalog` define también los **sufijos permitidos por backend** (en OpenTelemetry, `smartcache.load.duration` se publica como `smartcache.load.duration.sum` y `smartcache.load.duration.count`, DM-6). Una batería compartida (`MetricCatalogContract`, en *test fixtures* del núcleo, **no publicada**) la ejecuta el módulo OpenTelemetry; en 0.2.0 la ejecutará también Micrometer.

### 8.3 Módulos
- `smart-cache-opentelemetry`: solo `opentelemetry-api`; instrumentos **observables** que leen `CacheStats`/`ManagerStats` en cada *callback*; spans opcionales (L2 y *loader*), **desactivados por defecto**.
- `smart-cache-micrometer`: diferido a 0.2.0 (DM-40). DM-7 se aplicará entonces.
- **Privacidad**: nunca claves ni valores en atributos, métricas, spans, mensajes de excepción ni logs **de ningún nivel** (incluido DEBUG) (AT-S07, AT-O06a). Los mensajes de terceros nunca se propagan (D-36).

---

## 9. Estrategia de pruebas y TDD Extreme

### 9.1 Librerías permitidas
**Solo** `io.mockk`, `kotlinx.coroutines` y JUnit Jupiter (`org.junit.jupiter`). Aprobado (DM-2): `kotlinx-coroutines-test`. Aserciones: `org.junit.jupiter.api.Assertions` (`assertThrows` reificado de Jupiter para Kotlin, helper propio `assertThrowsSuspend<T>` en testFixtures (firma fijada en T-0.5; `assertThrows` de Jupiter no acepta bloques `suspend`). Se aceptan como **infraestructura de ejecución** (no librerías de prueba): `junit-platform-launcher` (requerido por Gradle) y las clases de la propia librería de terceros que un módulo adapta (Jackson, OpenTelemetry API, kotlinx.serialization, lz4-java, `jackson-module-kotlin` para los `data class` de Kotlin) y, solo en el job `contract-valkey`, el binario `valkey-server` (DM-41). Kover aprobado. Spotless/ktlint, validación ABI (DM-3) y plugin CycloneDX (DM-42) **aprobados**; Dokka, plugin de publicación de terceros y JMH **no adoptadas** (DM-3). MockK con JDK ≥ 21 requiere `-XX:+EnableDynamicAgentLoading` en la JVM de pruebas; no uses *value classes* en firmas mockeadas (por eso el SPI usa `ttlMillis: Long`); los colaboradores con `kotlin.time.Duration` se simulan con `FakeSmartCache` en testFixtures (AT-J06, AT-J07).

### 9.2 Niveles (source sets por módulo)
| Nivel | Source set | Propósito | Real | Simulado |
|---|---|---|---|---|
| U — unitaria | `test` | una clase aislada | la clase | colaboradores (mockk o fakes triviales) |
| I — integración entre capas propias | `integrationTest` | ≥ 2 componentes propios | manager, coordinador, publisher, bus, L2, L1 | **fakes del testkit** y reloj virtual |
| AD — adaptador | `test` del módulo | frontera con lo externo | el adaptador | mockk sobre `ValkeyCommands`, `Meter`, mappers; **sin Valkey real** |
| C — contrato | `testFixtures` del núcleo + clase concreta por implementación | mismo comportamiento en toda implementación | `InMemory*` y `Valkey*` sobre `FakeValkeyCommands` | — |
| CR — contrato real | `contractTest` del módulo valkey (excluido de `build`; solo lo ejecuta el job `contract-valkey`) | la frontera real con GLIDE y Valkey | `Valkey*` sobre `GlideStandaloneCommands`/`GlideClusterCommands` y `valkey-server` | — |
| A — aceptación de consumidor | `acceptanceTest` (Kotlin **y** Java) en cada módulo que aporta API | API pública como la usa un cliente | todo el stack propio | fuente de la verdad simulada (`FakeSourceOfTruth`) |
| INV — invariante | `integrationTest` o unitaria, según el invariante | un test por invariante | stack propio | fakes con fallos programables |
| B — build/script | `build-logic/src/test` (verificadores) | reglas del repositorio | tareas Gradle y scripts | fixtures negativos |

Valkey real: en spikes manuales (S-1…S-4), en el job de CI `contract-valkey` (T-6.6, DM-41: binario `valkey-server` compilado desde el tarball fuente de `VALKEY_VERSION_FOR_CI` con SHA-256 verificado, sin Docker; standalone y cluster de 3 primarios; sin TLS y con un usuario ACL restringido) y en la ejecución manual T-6.5 (TLS y *failover*), con ADR como evidencia. `./gradlew build` nunca necesita Valkey. Los módulos de `acceptanceTest` con API de varios módulos (`smart-cache-jackson2` usa core + testkit) viven en el módulo que aporta la API, nunca en core.

### 9.3 Mecánica rojo → verde (D-14)
- Cada prueba JUnit nace con `@Tag("RED")` y `@Tag("<ID>")`; el nombre de la función es el ID con `_` (`AT_K03_loaderNull_isNotCached`).
- **Exclusión**: `test`, `integrationTest` y `acceptanceTest` excluyen `RED` (`excludeTags("RED")`) en **todos** los módulos. Así `./gradlew build` nunca ejecuta pruebas en rojo y ninguna RED rompe `main`.
- **Ejecución en rojo**: solo con las tareas `testRed`, `integrationTestRed` y `acceptanceTestRed` por módulo, filtrando por ID: `./gradlew :<módulo>:testRed --tests "AT_K03*"`.
- **`verifyRedIsRed`** (job `verify` de `ci.yml`; se crea en T-0.7 y corre desde T-0.9): (1) borra `build/test-results` antes de empezar; (2) ejecuta todas las tareas `*Red`; (3) para cada prueba RED con su ID: **ausencia de resultado = fallo**; resultado *passed* = fallo (RED que pasa antes de tiempo); *failed* válido solo si la **cadena de causas** de la excepción (la propia excepción, su `cause`, recursivamente, y las suprimidas) contiene un `NotImplementedError` cuyo mensaje es `An operation is not implemented: T-x.y` con `T-x.y` igual a la dueña de la prueba **o** a una tarea del cierre transitivo de `Depende` de la dueña (C-1: los *stubs* nombran la tarea que implementa el símbolo, Anexo A); un `AssertionError` sin ese `NotImplementedError` en su cadena = fallo de herramienta («rojo sin TODO»: el ejecutor debe hacer que el *stub* lance `TODO`); un *timeout* de `runTest` (`RED_TEST_TIMEOUT`) = RED no válido (la prueba no llegó al stub: se revisa la tarea, no se relaja el criterio); cualquier otra excepción = fallo de herramienta. Con 0 pruebas RED en el repositorio la tarea termina en verde e imprime `0 RED tests` (su no vacuidad la prueba UT-RED-TAG con fixtures); (4) no usa `ignoreFailures` silencioso: termina con código ≠ 0 y lista los incumplidores.
- **Prohibido** envolver el sistema bajo prueba en `try`/`runCatching` dentro de una prueba RED; la excepción esperada se verifica con `assertThrows` explícito.
- **RED que pasa antes de tiempo**: el tag se quita en un commit **separado** que cita la evidencia (qué tarea previa ya cubre el comportamiento) y lo aprueba el mantenedor. Nunca se corrige dentro del PR de implementación.
- `verifyNoRedLeft` (T-11.3) falla si queda cualquier tag `RED`.
- **Comprobación estática de stubs** (`check-traceability.sh`, T-0.7; activa desde T-R.1): cada `TODO("<T-x.y>")` nombra la tarea de la columna «Implementa» del Anexo A, y esa tarea está en el cierre transitivo de `Depende` de la dueña de cada prueba que lo ejercita. Si no se cumple, el script falla antes de ejecutar pruebas.
- Las pruebas RED con tiempo virtual usan `runTest(timeout = RED_TEST_TIMEOUT)`. Los *stubs* de T-R.1 nunca suspenden: lanzan `TODO` al entrar.
- **Nivel B** (reglas de build, scripts): no usa `RED`; se demuestra que la comprobación no es vacua con un fixture negativo llamado `<ID>_neg` (p. ej. `AT_M01_neg`) en `build-logic/src/test` (o `scripts/test/` para scripts de shell, ejecutados por `build-logic` con `ProcessBuilder`). El NEG viola **exactamente** la regla de su comprobación y la prueba del NEG afirma que la comprobación falla con el mensaje esperado. Única excepción: la parte manual de AT-OS03 (fusionar un PR sin *bypass*), cuyo NEG automatizado es un JSON de *ruleset* incorrecto que `verify-repo-protection.sh --from-file` rechaza.
- Cada verificador de build falla si analiza 0 clases o 0 archivos, salvo `verifyRedIsRed` (ver arriba). Cada verificador tiene dos casos: el NEG sintético (se cierra en su tarea, T-0.8a/b) y el positivo sobre el código real (se cierra en T-R.1 o en la tarea que crea ese código; AT-M03 y AT-M10 se re-ejecutan según §11.1).
- El esqueleto de T-R.1 usa `TODO("<T-x.y>")` con la tarea de la columna «Implementa» del Anexo A y compila **sin** `-Werror`; `-Werror` (`allWarningsAsErrors`) se activa en T-5.6.
- `koverVerify` no forma parte de `build` hasta T-9.5; el job `verify` lo ejecuta como informativo antes.
- Las pruebas de módulo (AD-*, CT-*-VKR y pruebas de valkey/jackson2/jackson3/kotlinx/compression/opentelemetry) se escriben en rojo como primer commit de su tarea; las de `core` y `testkit` las escriben las tareas de Fase R (T-R.2a/b/c1/c2/d).

### 9.4 Tiempo virtual (DM-2 decidida: se aprueba `kotlinx-coroutines-test`)
Las pruebas con tiempo usan `runTest` y `TestScope.testScheduler`; el ticker de Caffeine y los relojes inyectados se derivan de `testScheduler.timeSource`. El código de producción recibe `wallClock`, `monotonicClock` y un `CoroutineScope`/dispatcher inyectables mediante `@InternalSmartCacheApi` (no son API pública). No se crea ningún puerto de tiempo propio (D-25). El aleatorio (jitter de L2 y del latido) llega por `RandomSource` (`@InternalSmartCacheApi`, `fun nextSymmetric(ratio: Double): Double`); en pruebas se inyecta `SeededRandomSource(TEST_RANDOM_SEED)` de testFixtures. El *dispatcher* del *scope* de la caché y del manager también se inyecta: en pruebas es el `StandardTestDispatcher` de `runTest`, de modo que ningún componente usa hilos reales salvo IT-12 e INV-I5 (PLAN-DEFECT-027), que son las únicas pruebas multi-hilo (`Dispatchers.Default`) y no usan tiempo virtual; INV-I5 solo usa el tiempo real como cota superior de espera, nunca como aserción, y entra en `flaky-check.sh`. Coordinador, heartbeat y watchdog corren en `backgroundScope` (kotlinx-coroutines-test ≥ 1.7).

### 9.5 Reglas y cobertura
Sin `Thread.sleep` en pruebas de concurrencia; un test inestable se arregla o se elimina. Constantes de prueba con nombre en `TestConstants` (`TEST_CALLER_COUNT` = 1_000, `TEST_OPERATION_COUNT` = 10_000, `TEST_RANDOM_SEED`, `TEST_FAILURE_COUNT` = 3). Los JDK de prueba se eligen con `-PtestJdk=11|17|21` (`javaLauncher` por tarea); la compilación usa toolchain JDK 21 con `-Xjdk-release`. **Kover**: ≥ `KOVER_MIN_LINE_PERCENT` por módulo publicado, uniendo `test` + `integrationTest` + `acceptanceTest`; se mide también ramas y `KOVER_MIN_BRANCH_PERCENT` se fija en T-9.5. Excluidos: `smart-cache-testkit` (publicado, sin cobertura exigida), BOM, examples, spikes y el paquete `...valkey.glide` (≤ `GLIDE_BOUNDARY_MAX_LINES`, sin lógica; `verifyGlideBoundarySize`). La cobertura **no sustituye** a los tests de invariantes. `testFixtures` no se publican. `scripts/flaky-check.sh` se ejecuta en T-5.6 (INV-*, AT-D*, AT-K06/K07) y de nuevo en T-7.4 (IT-01…IT-11).

---

## 10. Requisitos

Pruebas por requisito: [TRACEABILITY.md](docs/plan/TRACEABILITY.md) (fuente: la columna REQ de ACCEPTANCE-TESTS.md). Las listas de esta tabla no usan rangos.

| ID | Tipo | Requisito | Criterio de aceptación medible |
|---|---|---|---|
| REQ-001 | F | Uso desde Kotlin. | Caché funcional (miss→hit) en ≤ `HAPPY_PATH_MAX_LINES_KOTLIN` líneas (§5.5), verificado por `verifySnippetBudget`; AT-K01, AT-K13, AT-K16. |
| REQ-002 | F | Uso desde Java 11+. | Mismo escenario en ≤ `HAPPY_PATH_MAX_LINES_JAVA` líneas con `CompletionStage`, sin `kotlin.*` en el código del consumidor; AT-J01, AT-J02, AT-J02b, AT-J03, AT-J04, AT-J05, AT-J06, AT-J07, AT-J08. |
| REQ-003 | F | JSON ↔ DTO con genéricos. | `List<UserDto>` y `Map<String, UserDto>` hacen ida y vuelta con Jackson 2 y 3 desde Kotlin (`jsonCodec<…>()`) y Java (`TypeRef`); los elementos son `UserDto`, no `LinkedHashMap`; AT-K02, AT-K02b, AT-K11, AT-J02, AT-J02b. |
| REQ-004 | F | Contrato del *loader*. | `null` no se cachea; excepción se propaga y no se cachea; `LoaderTimeoutException` a `loadTimeout`; `TEST_CALLER_COUNT` llamadores ⇒ 1 invocación; AT-K03, AT-K04, AT-K05, AT-K06, AT-K07, AT-K15, AT-J03, AT-J04, AT-J07; INV-I6. |
| REQ-005 | F | Fuentes de la verdad diversas y transparentes. | La librería no importa JDBC/HTTP (AT-M01); fuente lenta, nula y que falla (AT-K08); contrato "invalidate después del commit" documentado (AT-K09, AT-OS04). |
| REQ-006 | F | Configuración sencilla. | Camino feliz de REQ-001/002 y variante de producción en ≤ `HAPPY_PATH_MAX_LINES_PRODUCTION` (AT-K21); todo parámetro salvo `keyPrefix` y los de `valkey.*` (obligatorios en el archivo, DM-44) con valor por defecto; configuración inválida falla al construir con mensaje claro (AT-C01); AT-K13, AT-J08. |
| REQ-007 | F | Coherencia de L1 entre instancias. | **Con el canal sano**, tras `put`/`invalidate`/`invalidateAll` en A, B no sirve el valor viejo desde L1 pasado `publishTimeout` de tiempo virtual (AT-K09, AT-K10, IT-01, IT-02, CT-BUS-IM, CT-BUS-VK, AD-06); "vence": L1 nunca supera el `expiresAt` de L2 (AT-K14); una lectura solapada nunca deja el valor viejo en L1 (AT-K19); INV-I1, INV-I1b, INV-I2. |
| REQ-008 | F | Degradación segura. | Pérdida de mensaje ⇒ vaciado de L1; silencio ⇒ `DEGRADED` en ≤ `heartbeatTimeout` + `WATCHDOG_PERIOD`; `gapEpisodesBeforeDegrading` episodios en `gapWindow` ⇒ `DEGRADED`; un corte que pierde mensajes de N orígenes cuenta como un episodio; recuperación tras `RECOVERY_CONSECUTIVE_HEARTBEATS`; AT-D05, AT-D06, AT-D07, AT-D08, AT-D09, AT-D10, AT-D11, AT-D15, AT-D16, IT-03, IT-04, IT-06; INV-I3, INV-I4, INV-I4b, INV-I5. |
| REQ-009 | F | Semántica de fallo de L2. | `get` `FAIL_OPEN`/`FAIL_CLOSED`; `put` según `writeFailurePolicy`; `invalidate` siempre lanza; publicación no confirmada ⇒ éxito + evento; `ttl` de `put` validado; cancelación durante el `SET` no deja el valor viejo en L1; AT-D01, AT-D02, AT-D03, AT-D04, AT-D12, AT-D13, AT-D14, AT-D20, AT-D21, AT-K18, AT-C04, IT-05, CT-L2-IM, CT-L2-VK, AD-02, AD-03, AD-04; INV-I8. |
| REQ-010 | NF | Modularidad y presupuesto de dependencias. | M-1…M-9 y presupuesto de JAR: AT-M01, AT-M02, AT-M03, AT-M05, AT-M06, AT-M07, AT-M08, AT-M08b, AT-M10, AT-M12, AT-M13, AT-M16, AD-01. |
| REQ-011 | NF | Agnóstica de framework. | Cero referencias a `io.vertx`, `io.ktor`, `org.springframework` en el JAR del núcleo (AT-M04); ejemplos compilan en CI (T-10.4). |
| REQ-012 | F | Observabilidad en el núcleo. | Cada evento de §5.6 se emite en su escenario y `CacheStats`/`ManagerStats` coinciden con la secuencia de eventos (AT-O01, AT-O02). |
| REQ-013 | F | Catálogo único y módulo OpenTelemetry. | Pasa `MetricCatalogContract` con el catálogo completo de §8.2 (AT-O03); spans desactivados por defecto (AT-O05a); *callbacks* con valores vigentes (AT-O07); *gauge* de salud con motivo (AT-O08a); AD-10. |
| REQ-014 | NF | Privacidad de la telemetría y de los errores. | Ningún atributo, métrica, span, mensaje de excepción, causa ni log (de cualquier nivel) contiene claves o valores (AT-S07, AT-O06a, AT-S10a, AT-S10b, AT-S10c). |
| REQ-015 | NF | Seguridad de serialización. | Sin serialización nativa de Java (AT-S01); sin tipado polimórfico (AT-S02, AT-S02b); `maxValueBytes` (AT-S03); flags/magic/formato desconocidos ⇒ no se pisan o se reparan según §7.2 (AT-S04, AT-K17); el lector de sobres nunca lanza ante bytes arbitrarios (UT-FUZZ-ENVELOPE); AD-08, AD-08b. |
| REQ-016 | F | Esquema del DTO en la clave y despliegue gradual. | Dos `effectiveSchemaVersion` no se pisan (AT-S05); la invalidación entre versiones borra ambas y evicta después del borrado (AT-S06, AT-S08, IT-07; INV-I9); un cambio de perfil o de códec no deja instancias sin L1 (IT-09). |
| REQ-017 | F | *Heartbeat* periódico por instancia. | En tiempo virtual cada instancia emite un `HEARTBEAT` por `heartbeatInterval` ± jitter con `sequence` consecutiva (AT-D09); el bucle de *polling* entrega y espera según `POLL_IDLE_DELAY_*` (AD-05). |
| REQ-018 | F | L1 acotado por entradas y por peso. | AT-K12, AT-K20, AT-N06. |
| REQ-019 | NF | Normas open source. | Archivos, SPDX, DCO, README con comparación y limitaciones, KDoc (AT-OS01, AT-OS02, AT-OS04, AT-OS05, AT-OS06, AT-OS07, AT-OS10, AT-DOC01). |
| REQ-020 | NF | Protección del repositorio activa antes de la Fase 1. | `scripts/verify-repo-protection.sh` pasa contra el estado de §2 (AT-OS03); DCO (AT-OS05); workflows seguros (AT-OS09, AT-OS11). |
| REQ-021 | NF | Cobertura. | Kover ≥ `KOVER_MIN_LINE_PERCENT` por módulo publicado; ramas ≥ `KOVER_MIN_BRANCH_PERCENT` (AT-COV01); cableado de Spotless y Kover: AT-M14. |
| REQ-022 | NF | Compatibilidad de bytecode y JDK. | AT-M09; AT-M15 (consumidor Kotlin 2.3, R-28); CI ejecuta las pruebas en JDK 11, 17 y 21 según DM-4 (AT-OS08). |
| REQ-023 | NF | Uso nominativo de Valkey. | README declara no afiliación y aviso de marca; sin logos (AT-OS04). |
| REQ-024 | F | Invariantes. | Un test por invariante (INV-I1…INV-I10, más INV-I1b e INV-I4b), verde `FLAKY_CHECK_RUNS` ejecuciones seguidas; estrés determinista (IT-08) y multi-hilo real (IT-12). |
| REQ-025 | F | Ciclo de vida. | `close()` idempotente; estados NEW/STARTED/CLOSED; nombre duplicado rechazado (AT-C02, AT-C03, AD-07; INV-I7). |
| REQ-026 | F | Formatos JSON y Protobuf (kotlinx.serialization). | Ida y vuelta de tipos `@Serializable`; un campo nuevo con default es ignorado por un lector antiguo; bytes corruptos ⇒ `CodecException(DECODE)`; el códec lo elige el consumidor o el perfil en la fábrica kotlinx; reglas de evolución documentadas; sobre JSON de forma fija; el núcleo no importa kotlinx (AT-P01, AT-P02, AT-P03, AT-P04, AT-P05, AT-P06, AT-E01, AT-M11). |
| REQ-027 | F | Compresión LZ4 por caché con umbral. | Payload bajo el umbral no se comprime; se usa el comprimido solo si ≤ 0,95 × original; lector sin el compresor ⇒ `Unsupported` sin pisar; tamaño declarado validado antes de descomprimir; reglas de wireId (AT-Z01, AT-Z02, AT-Z03, AT-Z04, AT-Z05, AT-Z06, AT-Z07, AT-Z08, AT-Z09, AT-E02, AD-14). |
| REQ-028 | F | Perfiles preconfigurados. | Un valor explícito gana siempre; ningún perfil activa compresión (DM-43); `LARGE_PAYLOADS` exige `maximumWeight`; `SIMPLE_JSON` = §6.6; ningún perfil guarda nulos (AT-PR01, AT-PR02, AT-PR03, AT-PR04, AT-PR05, AT-PR06, UT-PROFILE). |
| REQ-029 | F | Caché de ausencias (*cache penetration*). | Con `negativeCacheTtl` un `null` no vuelve a invocar al *loader* hasta que vence; sin TTL no se cachea; `put` e `invalidate` la sustituyen o eliminan; `0 < ttl ≤ l2Ttl`; una ausencia leída de L2 se guarda en L1 sin llamar al `Weigher` (AT-N01, AT-N02, AT-N03, AT-N04, AT-N05, AT-N06). |
| REQ-030 | F | Modo de invalidación `TTL_ONLY`. | Solo con `invalidation.mode=ttl-only` y `acknowledgeStaleL1=true` en el archivo (DM-44); sin bus ni coordinador; `health` siempre `Healthy`; L1 de otras instancias acotada por `l1Ttl`; opciones de canal rechazadas (AT-T01, AT-T02, AT-T03). |
| REQ-031 | NF | Métricas de codec y compresión. | Contadores de tiempo solo cambian en la ruta de L2; un *hit* de L1 no altera los acumulados (AT-O09). |
| REQ-032 | F | Tipos soportados por formato. | Cada caso de la matriz de §5.4 tiene una prueba; un `null` raíz nunca se guarda; `null` dentro de lista en PROTOBUF ⇒ `CodecException(UNSUPPORTED_SHAPE)` sin escribir; tipos recursivos rechazados en PROTOBUF (AT-TY01, AT-TY02, AT-TY03, AT-TY04, AT-TY05, AT-TY06, AT-TY07, AT-TY08, AT-TY09). |
| REQ-033 | NF | Mensajes de error directos. | Mensajes en inglés, una línea, ≤ 120 caracteres ASCII, sin claves ni valores (AT-MSG01). |
| REQ-034 | NF | Lectura de L2 no confiable, canal con ACL y operaciones seguras en cluster. | Antes de decodificar: tamaño y profundidad acotados (AT-E03, AT-E04, AT-E05, UT-FUZZ-JSONDEPTH); la ACL de claves y canal está documentada (AT-S09); el cierre del suscriptor es ordenado (AD-18); el módulo no usa `getPubSubMessage` (AT-V01); `invalidateAll` en cluster reparte por slot (AD-17). |
| REQ-035 | NF | Conexión a Valkey segura por defecto. | El archivo exige TLS y nombres de variables de credenciales salvo `valkey.insecureForLocalDevelopment=true`, que avisa en WARN (AD-19; DM-44); la plantilla ACL de `operations.md` permite exactamente las operaciones de la librería (CT-ACL-VKR); la conexión TLS rechaza certificados no confiables y nombres de host incorrectos (CT-TLS-VKR). |
| REQ-036 | F | Cortacircuitos de L2. | Tras `l2FailuresToOpen` fallos seguidos, las operaciones fallan sin contactar L2; una sola sonda en `HALF_OPEN`; espera con *backoff* hasta `l2CircuitOpenMax` (UT-BREAKER, AT-B01, AT-B02, IT-11). |
| REQ-037 | F | Aislamiento por namespace. | `keyPrefix` obligatorio (AT-C01); dos managers con prefijos distintos sobre el mismo L2 y bus no se afectan (IT-10). |
| REQ-038 | NF | Robustez del canal frente a mensajes manipulados. | Mensajes duplicados, envejecidos, con salto de secuencia excesivo o que suplantan el origen propio se descartan de forma visible (AT-D17, AT-D18, AT-D19, AT-D19b, AT-D22, AD-05b; INV-I10); el decodificador nunca lanza ante bytes arbitrarios (AT-D11, UT-FUZZ-WIRE). |
| REQ-039 | NF | Cadena de suministro y publicación verificable. | Dependencias verificadas por SHA-256 y PGP (AT-OS13); `SECURITY.md` con contenido mínimo (AT-OS12); `release.yml` produce SBOM y atestación sin secretos (AT-OS11). |
| REQ-040 | NF | Contrato real automatizado y plataformas. | Los contratos `L2StoreContract` y `BusContract` pasan contra Valkey real, standalone y cluster, en CI (CT-L2-VKR, CT-BUS-VKR, CT-TLS-VKR, AT-OS14); la compresión se prueba en musl (AT-OS15). |

---

## 11. Fases y tareas

Esfuerzo: S = 0,5 d · M = 1 d · L = 2,5 d. `Pruebas` = IDs **poseídos** por la tarea (los define ACCEPTANCE-TESTS.md, columna *Dueña*; en listas se hereda el prefijo: `AT-K03, K04`; no hay rangos). Toda tarea se cierra con la **DoD de §0.10**; la columna `Pruebas / aceptación` añade lo específico de la tarea. Una tarea marcada ⚠ excede "PR pequeño" por decisión explícita.

### Fase 0 — Gobernanza y bootstrap (G0: protección activa antes de la Fase 1)
| ID | Tarea | Depende | Esf. | Pruebas / aceptación |
|---|---|---|---|---|
| T-0.1 | **Repo privado y commit inicial** (único *push* directo permitido): crear el repo **privado**; `LICENSE` Apache-2.0, `NOTICE`, `README.md` mínimo, `.gitignore` (lista en Anexo C), `CODEOWNERS` (informativo, no requerido: DM-1 opción D), `.github/workflows/ci.yml` mínimo (Anexo C) con el job `ci`; identidad git con correo `noreply` (criterio: `git log --format='%ae %ce'` solo con `@users.noreply.github.com`, salvo `noreply@github.com` en el committer de los squash que GitHub hace desde la web; enmienda 2026-12-11, ADR-031 punto 3e); `docs/adr/` con README índice; activar *Keep my email addresses private* y *Block command line pushes that expose my email*; revisión de `git ls-files` antes del primer push. Re-verificar el nombre (V-16). | — | S | Job `ci` visible en un PR de prueba. **No** se exige DCO aquí (lo instala T-0.2). |
| T-0.2 | **Protección y visibilidad (G0)** — acción guiada del mantenedor: ruleset de `main` según §2 (DM-1 opción D); instalar la app **DCO2** [VERIFICAR nombre y configuración] y su check `DCO`; requerir `ci` y `DCO`; merge por squash; secret scanning, push protection, Dependabot alerts, code scanning; aprobación manual de workflows externos; `GITHUB_TOKEN` de solo lectura; 2FA obligatorio en la cuenta del mantenedor (llave hardware). Crear `scripts/verify-repo-protection.sh` (`gh api`; opción `--from-file <json>` para su NEG) que verifica exactamente §2 y sale ≠ 0 si difiere. Prueba (1): el mantenedor fusiona un PR de prueba sin bypass, y `ci`/`DCO` bloquean hasta pasar. Después se hace público el repo. Resolver V-12 y V-13; verificar el namespace `io.github.<github-user>` en Central Portal y generar la clave GPG en llave hardware (prerrequisitos de T-11.1, V-14); escribir ADR-006 y ADR-008; ruleset que protege los tags `v*` (solo mantenedor); activar *Private vulnerability reporting*. | T-0.1 | M | AT-OS03, AT-OS05; **GATE G0**. Excepción temporal mientras el repositorio sea privado: T-0.3 a T-0.9 no esperan a T-0.2 (ADR-031, **Aceptado**) |
| T-0.3 | **Normas OSS** (PR): `CONTRIBUTING.md` (DCO, `git commit -s`, corregir *sign-off* faltante con `git commit --amend -s` / `git rebase --signoff`, correo `noreply` de GitHub y V-13), `CODE_OF_CONDUCT.md`, `SECURITY.md` con el contenido mínimo de §12, `MAINTAINERS.md` (incluye el procedimiento de emergencia si DCO2 no responde, §12), plantillas de issues y PR (la de PR incluye la lista DoD de §0.10), `CHANGELOG.md`, `docs/adr/` con ADR-000 y ADR-014 (V-15), aviso de marca en README. | T-0.2 | M | AT-OS01, OS06, OS07, OS12 |
| T-0.4 | **Registro de decisiones**: ADR-009 (DM-2 aprobada), ADR-010 (DM-3 y DM-42) y ADR-004 (DM-4) en estado Aceptado. DM-15 y DM-16 se registran en ADR-017 (T-4.6a) y ADR-007 (T-0.8a); DM-13 en ADR-015 (T-8.1); DM-20 en ADR-029 (T-6.4); DM-39 en ADR-025 (T-5.9); DM-40 y DM-41 en ADR-026 (T-6.6). | T-0.2 | S | ADR-009, ADR-010, ADR-004 en estado Aceptado |
| T-0.5 | **Versiones, wrapper y verificación de dependencias**: `gradle/libs.versions.toml` (único lugar de versiones, con fecha de consulta); Gradle wrapper con `distributionSha256Sum`; fijar `languageVersion` y `apiVersion` = 2.3 y comprobar que el JAR se consume desde Kotlin 2.3 **[VERIFICAR]** (R-28); añadir dependencias de prueba de §9.1 (incluye `jackson-module-kotlin`, `junit-platform-launcher`; **[VERIFICAR]** `assertThrows` reificado); fijar parches LTS de Jackson exactos; fijar `kotlinx-serialization-json` y `-protobuf` 1.11.0 y `lz4-java` 1.15.0 (V-23, V-26); **`gradle/verification-metadata.xml`** generado con `./gradlew --write-verification-metadata pgp,sha256 help` y con `<verify-metadata>true</verify-metadata>` y `<verify-signatures>true</verify-signatures>`; las claves PGP confiables se listan en ese archivo con su huella; un artefacto sin firma se acepta solo por SHA-256 y queda listado en `docs/unsigned-dependencies.md` con la razón. ADR-027. **[VERIFICAR]**: comportamiento de Gradle con artefactos sin firma y `verify-signatures=true`; se comprueba en un spike antes de cerrar T-0.5. | T-0.4 | S | AT-OS13; `./gradlew help` OK con la verificación activa |
| T-0.6 | **CERRADA (2026-12-15); PR #18 fusionado en `develop` (squash, `91b2a05`).** DoD verificado: AT-M06, AT-M09, AT-M13, AT-M14 y AT-M15 con sus pruebas de build-logic (12 pruebas en verde con `cleanTest`); AT-OS16 y AT-OS17 con las pruebas de `scripts/test/`; paso 4 con riesgo aceptado (R-65, ADR-027); paquete base `io.github.edgar2701.smartcache` en `gradle.properties`. Pendientes movidos: cableado de `check` y AT-M en `ci.yml` a T-0.9; firmantes de Spotless y ktlint, reevaluar al final del proyecto; `-PtestJdk=17` sin ejecutar (no hay JDK 17 local). Historial: **Estado (2026-12-14):** pasos 0 a 3 y 7 hechos en PR #15 (fusionado en `develop`, `e239887`); paso 4 parcial (JetBrains y Kotlin contrastados; kotlinx y lz4 pendientes); pasos 5 y 6 hechos (AT-M15 y restricción de `kotlin-stdlib`, AT-M13); andamiaje en curso: AT-M06 y AT-M09 en verde (PR #17); source sets `integrationTest`/`acceptanceTest`/`testFixtures`, `compileOnly` de jackson2, jackson3 y opentelemetry, tareas `integrationTest`/`acceptanceTest` (JUnit Platform, JDK 21 por defecto y `-PtestJdk`) y `junit-bom` en verde (rama `t-0.6/source-sets-compileonly`, cada paso con su RED; el camino de `-PtestJdk=17` no se ha ejecutado por falta de JDK 17 local); Spotless con ktlint 1.8.0 en la raíz (`spotlessCheck` en `check`) y Kover cableado en los 8 módulos publicados, sin umbrales (T-9.5) y con `koverVerify` fuera de `check` (en verde, con la metadata regenerada); validación ABI hecha, con `checkKotlinAbi` fuera de `check` hasta T-R.1 (AT-M13). Paso 4: kotlinx y lz4-java con riesgo aceptado por el mantenedor (2026-12-15; R-65, ADR-027) hasta T-11.1, con revisión obligatoria antes de publicar. Paquete base `io.github.edgar2701.smartcache` definido en `gradle.properties` (decisión del mantenedor, 2026-12-15). Firmantes de Spotless (`2820DE9F…`) y ktlint (`ADBC987D…`): sin fuente oficial en sus README ni en su política de seguridad; riesgo aceptado hasta el final del proyecto, para reevaluar (R-65). El cableado de `check` y de AT-M en `ci.yml`, movido a T-0.9. **Andamiaje de módulos**: `settings.gradle.kts` con los 8 módulos publicados y el BOM (`java-platform`), *convention plugin* `kotlin-library` (no hay `published-module` separado: todo módulo publicado lo usa, y la publicación es de T-11.1), *source sets* `integrationTest`/`acceptanceTest`/`testFixtures` (y `contractTest` solo en valkey, excluido de `build`), toolchain JDK 21 + `-PtestJdk`; `options.release = 11` en `JavaCompile` (17 en jackson3); `jvmArgs` con `-XX:+EnableDynamicAgentLoading` solo si el JDK de prueba es ≥ 21; `compileOnly` también en `testImplementation`; `junit-bom`; `jvmTarget` + `-Xjdk-release`, `-jvm-default=enable` explícito, `explicitApi()`, Spotless+ktlint y validación ABI (`abiValidation {}`, DM-3; el dump inicial se genera en T-R.1 y todo cambio de API exige actualizarlo), Kover cableado **sin** `koverVerify` en `build`; tareas `Jar` con `isPreserveFileTimestamps = false` e `isReproducibleFileOrder = true`. **Deudas aplazadas a esta tarea** (enmienda 2026-12-11; origen: ADR-027 puntos 3 a 9, ADR-010 y auditoría externa). Orden: (0) primer paso: `ci.yml` ejecuta `scripts/check-gradle-verification.sh`, `scripts/check-oss-docs.sh` y `scripts/test/*`, y el job `ci` falla si alguno falla; (1) reimplementar AT-OS13 según su definición enmendada el 2026-12-13 (SHA-256 **o** `<trusted-key>` propia por componente; la prueba sigue siendo de T-0.5) y endurecer `scripts/check-gradle-verification.sh`: rechazar cualquier `regex="true"` (AT-OS16) y comparar huellas por sufijo exacto, con el RED antes de tocar la metadata; (2) regenerar `gradle/verification-metadata.xml` desde cero con Gradle (`--write-verification-metadata pgp,sha256`, `GRADLE_USER_HOME` nuevo y `--rerun-tasks`) con las claves ya presentes en `gradle/verification-keyring.keys`: Gradle escribe SHA-256 solo para los artefactos sin firma y una `<trusted-key>` para los firmados, y escribe también entradas `regex="true"`, que se **expanden** una por una a una `<trusted-key>` por componente (`group`, `name`, `version`) con un script versionado y probado que lee el firmante de la firma de cada artefacto; no se edita a mano ni se añade `<ignored-keys>`; (3) la metadata resultante pasa `./gradlew help` con verificación estricta en un `GRADLE_USER_HOME` nuevo; si algún artefacto sigue fallando se abre un `plan-defect` y no se relaja ningún criterio; (4) contrastar contra páginas oficiales las huellas críticas (Gradle, Kotlin, kotlinx, Valkey/glide, Caffeine) en el primer PR de la tarea, y el resto antes de T-11.1; (5) R-28: verificar el consumo del JAR propio desde Kotlin 2.3 con un consumidor Kotlin 2.3; (6) alinear `kotlin-stdlib` con el plugin 2.3.21; (7) completar ADR-010 con ≥ 2 alternativas evaluadas para Spotless+ktlint y para la validación ABI (la plantilla lo exige y hoy la tabla no las tiene). | T-0.5 | M | AT-M06, AT-M09 (con NEG), AT-M13, AT-M14, AT-M15 (con NEG), AT-OS16 (rechaza `regex="true"`; NEG con fixture), AT-OS17 (`ci` ejecuta `scripts/` y `scripts/test/`; NEG sin esos pasos) |
| T-0.7 | **CERRADA (2026-12-15), PR #19 fusionado en `develop` (squash, `525e088`).** **Herramientas TDD**: `testRed` por módulo y source set, `verifyRedIsRed` (regla de §9.3, con el cierre transitivo de `Depende` leído de PLAN §11), `verifyNoRedLeft`; `scripts/check-traceability.sh` (reglas de TRACEABILITY.md: cada REQ con prueba; cada prueba con una sola dueña que coincide con PLAN §11; dueña presente en el cierre transitivo de `Depende` de las tareas que crean su módulo; cada ID con exactamente un `@Tag("<ID>")` en el código una vez exista; cada INV de §6.2 con su prueba; gramática de IDs sin rangos) y `scripts/flaky-check.sh` (`FLAKY_CHECK_RUNS`). El primer PR de T-0.7 ejecuta `check-traceability.sh` sobre los documentos del plan y adjunta su salida (0 errores) en el PR. | T-0.6 | M | UT-RED-TAG, UT-FLAKY; `check-traceability.sh` sale con 0 sobre PLAN, ACCEPTANCE y TRACEABILITY; rechaza en `Depende` cualquier valor que no sea un ID de tarea o de spike (p. ej. un ADR) |
| T-0.8a | **CERRADA (2026-12-15), PR #20 fusionado en `develop` (squash, `9e75c74`).** **Comprobaciones de modularidad (M-1…M-5, M-7…M-9)** con fixtures negativos y ADR-007; fija `ALLOWED_CORE_TRANSITIVE_COORDINATES` y `THIRD_PARTY_OWNER_BY_GROUP`. | T-0.6 | M | AT-M01, M02, M03, M04, M05, M07, M11, M16 |
| T-0.8b | **CERRADA (2026-12-16), PR #21 fusionado en `develop` (squash, `9164783`).** AT-M10 y AT-M12 solo con negativos hasta T-11.1 y la declaración de dependencias de cada módulo (decisión del mantenedor). **Alcance entregado en T-0.8b:** AT-OS02, AT-S01, AT-M08 (mecanismo de `verifyCoreJarSize` con límite de prueba) y las reglas puras de POM (AT-M10, AT-M12, solo negativos). **Fuera de T-0.8b:** el POM real con `<scope>provided</scope>` (T-11.1, con `maven-publish`); `verifySnippetBudget` (sus AT son de T-5.2b, T-5.5 y T-10.4); `verifyGlideBoundarySize` (AD-01, T-6.1). **Comprobaciones de publicación y repo**: mecanismo `verifyCoreJarSize` (valor en T-9.5), comprobación SPDX (AT-OS02) y escaneo de serialización nativa (mecanismo de AT-S01). | T-0.6 | M | AT-M08, OS02, S01, AT-M10 (solo NEG; positivo con maven-publish en T-11.1), AT-M12 (solo NEG; positivo al declarar las dependencias) |
| T-0.9 | **CERRADA (2026-12-16), PR #23 fusionado en `develop` (squash, `d49b639`).** CI completo: `ci.yml` con matriz `build (11)`, `build (17)`, `build (21)` (jackson3 solo 17 y 21, AT-OS08) y un **job agregador `ci`** con `needs` sobre toda la matriz y `if: always()`, que falla si cualquier job falla; job `verify` (`verifyRedIsRed`, `check-traceability.sh`) incluido en `ci`; `dependency-review`, CodeQL (`security-events: write` solo en su job) y `dependabot.yml` con ecosistemas `github-actions`, `gradle`, `/spikes` y `/examples`; ejecución en `ci.yml` de `./gradlew check` y `./gradlew -p build-logic test` (cableado movido desde T-0.6); acciones fijadas por SHA; workflows sin `pull_request_target`, `workflow_run`, `issue_comment`, `secrets: inherit` ni `secrets.*`. **Decisión del mantenedor (2026-12-16):** `codeql` y `dependency-review` solo se ejecutan en repos públicos (`if: !github.event.repository.private`), porque en repos privados requieren GitHub Advanced Security; el agregador `ci` acepta `skipped` en esos dos jobs solo si el repo es privado. | T-0.7, T-0.8a, T-0.8b | M | AT-OS08, OS09, OS10 |

**Aceptación Fase 0**: G0 cumplido; `./gradlew build` pasa en limpio; todos los commits con `Signed-off-by` y DCO verde; `check-traceability.sh` en verde.

### Fase R — Esqueleto y pruebas en rojo (especificación ejecutable)
| ID | Tarea | Depende | Esf. | Pruebas / aceptación |
|---|---|---|---|---|
| T-R.1 | **CERRADA (2026-12-16), PR #25 fusionado en `develop` (squash, `91f6fe0`).** Plan-defects abiertos para decisión del mantenedor: PLAN-DEFECT-002 (`InMemoryL2Store`), PLAN-DEFECT-003 (filas añadidas al Anexo A), PLAN-DEFECT-004 (parámetros de `FaultRule`). Hueco sin registrar: `SmartCacheSettings` (§5.2, §5.5, DM-44). **Esqueleto compilable** según el Anexo A (§11.2): API pública (§5), SPI y puerto (§5.6), tipos internos con firma, constantes (§6.6), ganchos internos, `UserDto`, `TestConstants`, `FakeSourceOfTruth`, `SeededRandomSource`, `TestJsonStringCodec` y **stubs** del testkit y de los fakes. Cada cuerpo no trivial es `TODO("<T-x.y>")` con la tarea de la columna «Implementa» del Anexo A; *data classes*, enumeraciones y constantes son reales. Sin `-Werror`. Genera el primer volcado ABI. | T-0.9 | M | `./gradlew compileKotlin compileTestKotlin` OK en todos los módulos; volcado ABI incluido; cada `TODO` nombra una tarea existente |
| T-R.2a | Escribir en rojo las pruebas de core y testkit de las Fases 2 y 3: AT-C01, AT-MSG01, UT-LOCALCACHE, UT-SINGLEFLIGHT, AT-K11, UT-CODECS, AT-J05, AT-J06, AT-J07, UT-JAVA-FACADE, AT-PR01, AT-PR02, AT-PR03, AT-PR04, AT-PR05, AT-PR06, UT-PROFILE, AT-N05, AT-Z01, UT-COMPRESSOR-SPI, CT-L2-IM, CT-BUS-IM, UT-FAULTY. | T-R.1 | M | `verifyRedIsRed` verde para estas pruebas. **CERRADA (2026-12-19), PR #28 fusionado en `develop` (squash, `fc4ceb1`).** Escritas y verificadas en rojo las 23 pruebas (`verifyRedIsRed`: 23, 0 problemas). Las dos pruebas de compresores prueban `CompressorRegistry` (registro interno de T-2.7, PLAN-DEFECT-014 opción B); el archivo `SMARTCACHE_CONFIG` queda para T-5.1. En la prueba de configuración, el caso de `gapWindow` va en el mismo método, por la regla 6 de `check-traceability.sh` (PLAN-DEFECT-015). Las decisiones de 008, 011, 013 y 016 están aplicadas en `docs/plan/`; 004 y 012 están aplicadas como propuesta. Siguen abiertos (PLAN-DEFECT-004 pasa a T-3.3; 012 a T-5.5; 014 a T-5.1; 015 a T-5.9; ver «Pendientes movidos» en esas filas). |
| T-R.2b | Escribir en rojo las pruebas de la Fase 4: AT-D11, UT-FUZZ-WIRE, UT-TRACKER, AT-S04, UT-ENVELOPE, UT-FUZZ-ENVELOPE, AT-D10, INV-I5, UT-PUBLISHER, AT-D09, AT-D05, AT-D06, AT-D07, AT-D08, AT-D15, AT-D16, AT-D17, AT-D18, AT-D19, AT-D19b, AT-D22, INV-I3, INV-I4, INV-I10, UT-COORDINATOR. | T-R.1 | M | `verifyRedIsRed` verde para estas pruebas. **CERRADA (2026-12-19), PR #29 fusionado en `develop` (squash, `8d40783`).** Escritas y verificadas en rojo las 25 pruebas (publicador, latidos, codec, sobre y coordinador). PLAN-DEFECT-017 a 023 aplicados; PLAN-DEFECT-024 y 025 resueltos y confirmados por el mantenedor (2026-12-17); PLAN-DEFECT-026: punto 1 (opción B) confirmado el 2026-12-17 y punto 2 (alcance del bit 0 en la prueba de sobres) abierto, pasa a T-4.3; PLAN-DEFECT-027 (pruebas con hilos reales contra §9.4) resuelto y aplicado (excepción en §9.4 y una prueba reescrita con tiempo virtual; la lectura de las opciones por prueba queda por confirmar, ver §15). PLAN-DEFECT-020: semántica de `overflowCount()` por episodio (decisión de 2026-12-19). |
| T-R.2c1 | Escribir en rojo las pruebas de core de las subtareas T-5.1, T-5.2a y T-5.2b: AT-K01, AT-K03, AT-K04, AT-K05, AT-K06, AT-K07, AT-K08, AT-K12, AT-K14, AT-K15, AT-K17, AT-K18, AT-K20, AT-D01, AT-D12, AT-C02, AT-C03, AT-CFG01, AT-CFG02, AT-CFG03, INV-I1b, INV-I4b, INV-I6, INV-I7, INV-I8. | T-R.1 | M | `verifyRedIsRed` verde para estas pruebas. **CERRADA (2026-12-21), PR #31 fusionado en `develop` (squash, `56a9c37`).** Escritas y verificadas en rojo las 25 pruebas (`verifyRedIsRed`: 73 RED en total, 0 problemas). Decisiones aplicadas: PLAN-DEFECT-028 (A), 029 (A), 030 (A y C), 031 (A), 032 (A, C y E), 033 (punto 1 B; puntos 2 y 3 A), 034 (A) y 035 (A y A). Las dos pruebas que usan `put` e `invalidate` no están en esta fila: pasaron de la columna Pruebas de T-5.2b a T-5.3 (PLAN-DEFECT-035, punto 1) y se escriben en T-R.2c2. Dependencias de build de testFixtures de `smart-cache-core` aprobadas (testkit y kotlinx-coroutines-test). |
| T-R.2c2 | Escribir en rojo las pruebas de core de las subtareas T-5.3 a T-5.9: AT-K09, AT-K10, AT-K16, AT-K19, AT-J01, AT-J03, AT-J04, AT-S03, AT-S05, AT-S06, AT-S08, AT-D02, AT-D03, AT-D04, AT-D13, AT-D14, AT-D20, AT-D21, AT-C04, AT-O09, INV-I1, INV-I2, INV-I9, UT-ENVELOPE-EXT, UT-FUZZ-JSONDEPTH, UT-BREAKER, AT-Z02, AT-Z03, AT-Z04, AT-Z05, AT-Z08, AT-Z09, AT-N01, AT-N02, AT-N03, AT-N04, AT-N06, AT-T01, AT-T02, AT-B01, AT-B02, AT-E01, AT-E02, AT-E03, AT-E04, AT-E05, AT-TY04. | T-R.1 | M | `verifyRedIsRed` verde para estas pruebas |
| T-R.2d | Escribir en rojo las pruebas de core de las Fases 7 y 9.1: IT-01, IT-02, IT-03, IT-04, IT-05, IT-06, IT-07, IT-08, IT-09, IT-10, IT-11, IT-12, AT-S07, AT-O01, AT-O02. | T-R.1 | M | `verifyRedIsRed` verde para estas pruebas |

Las pruebas de nivel B y las de los módulos distintos de core y testkit se escriben en rojo (o con su NEG) como primer commit de su propia tarea (§9.3).

### Fase 1 — Spikes manuales (validación contra Valkey real; **fuera de la suite**)
Código en `spikes/` (proyecto Gradle independiente). Valkey local instalado con el gestor de paquetes de la plataforma o compilado desde el tarball de `VALKEY_VERSION_FOR_CI`; cluster local con el binario `valkey-server` (3 primarios, sin Docker). Cada spike produce un ADR con comando exacto, entorno (SO, JDK, versión de Glide y de Valkey; **sin hostnames ni rutas personales**) y datos medidos.
| ID | Pregunta y procedimiento | Depende | Esf. | Aceptación |
|---|---|---|---|---|
| S-0 | Crear `spikes/` como build independiente (`includeBuild`) que consume los `testFixtures` de core; sin él, S-1…S-4 y T-6.5 no compilan. | T-0.5, T-0.6, T-R.1 | S | `spikes` compila y ejecuta un test de humo contra los `testFixtures`; `spikes/` consume también `smart-cache-valkey` por `includeBuild` (necesario para T-6.5). |
| S-1 | **Ejecutado en parte (V-28)**: G1–G5 y G10 OK; G4 corrige el orden de argumentos de `publish` (DM-38). **Pendiente y obligatorio**: (a) CROSSSLOT en cluster con un lote de `UNLINK` de ≥ 10 claves en slots distintos (AD-17); (b) **V-31**: nombres exactos en GLIDE 2.6.0 de la activación de TLS, de las credenciales (usuario y contraseña) y del método de rotación de contraseña, para standalone y cluster, y una conexión real con TLS + ACL que hace `SET`/`GET`. Medición en vivo contra `valkey-server` (ADR-030): (b1) firma exacta de `updateConnectionPassword` en GLIDE 2.6.0: tipo de la contraseña (`String` o `CharArray`), número de argumentos (1 o 2, y significado de `immediateAuth`); (b2) con `>old` y `>new` activas a la vez en la ACL (`ACL SETUSER`), que ambos clientes (comandos y suscriptor) siguen autenticados tras `updateConnectionPassword`; (b3) al retirar `>old`, qué cliente se desconecta, cuándo y si reconecta solo con `>new`; (b4) si GLIDE exige `String`, que la conversión queda encapsulada en los adaptadores GLIDE sin cambiar la API pública; (c) qué raíces de confianza usa GLIDE para validar el certificado (las del sistema, las de la JVM u otras). Ejecutar en Linux x86_64 (la plataforma de CI) y en la del desarrollador; las demás se documentan como no probadas. | T-0.2, T-0.5, S-0 | M | ADR-001 con firmas, snippet ejecutado y salida de (a), (b1)–(b4) y (c). Si `SCAN` de cluster no sirve: ADR propone alternativa para `invalidateAll` y §6.3 queda `OBSOLETA`. |
| S-2 | **Ejecutado en parte (V-28, G6–G8, G10)**. **Pendiente y obligatorio**: (a) fallo de nodo y *failover* en cluster: mensajes perdidos, tiempo de re-suscripción y si se pierde la última escritura confirmada (V-32); (b) **episodios**: 5 publicadores a 1 msg/s cada uno + 1 suscriptor; cortar 20 veces el suscriptor con `CLIENT KILL TYPE pubsub`; medir por corte cuántos orígenes presentan hueco y confirmar que el coordinador de `spikes/` cuenta **un** episodio por corte y no pasa a `DEGRADED` (D-19); (c) **V-30**: dos clientes con `SELECT 0` y `SELECT 1` suscritos al mismo canal reciben el mismo mensaje; (d) permisos ACL mínimos para el cliente de comandos y para el suscriptor (canales y comandos de *handshake* de GLIDE), que alimentan la plantilla de `operations.md`; (e) versión mínima de GLIDE con suscripción dinámica + *polling* y si se puede suscribir un cliente creado sin configuración de pub/sub. | T-0.2, T-0.5, S-0 | L | ADR-002 con una tabla por apartado (cortes, perdidos, orígenes con hueco por corte, episodios, re-suscripción p50/p99) y la plantilla ACL probada. Confirma o refuta D-7, D-19 y `DEFAULT_HEARTBEAT_TIMEOUT`. |
| S-3 | Latencia p50/p99 de `GET` 1 KiB y `PUBLISH` locales (100_000 operaciones) para calibrar `DEFAULT_L2_REQUEST_TIMEOUT` y `DEFAULT_PUBLISH_TIMEOUT`. | S-1 | S | ADR-003b con números de referencia. |
| S-4 | **Resuelto (V-28, G9)**. Confirmar V-2 en ejecución: ¿`mockk<BaseClient>()` carga la nativa? ¿qué ocurre en una plataforma sin nativa en el uber jar? | S-0 | S | ADR-005: justifica `ValkeyCommands`; si mockk **no** carga la nativa, se reevalúa D-8. |
| S-5 | **Resuelto (V-29)**: sí cae a `LZ4JavaSafe`, en silencio, con round-trip correcto. Documentar el método exacto (classloader que oculta `liblz4-java`) y la clase resultante. | T-0.5 | S | ADR-020, sección LZ4: método exacto y clase resultante. |
| S-6 | **Resuelto para LZ4 (V-29)**: macOS arm64, Linux amd64 y arm64 (glibc) y Alpine arm64. Alpine amd64 lo cubre el job de CI `compression-musl` (AT-OS15). Solo queda copiar la tabla de V-29 en ADR-020. | T-0.5 | S | ADR-020: tabla entorno × resultado para LZ4. |

**Puerta**: la Fase 6 requiere ADR-001, ADR-002 y ADR-005 aceptados. Las Fases 2–5 no dependen de Glide.

### Fase 2 — Núcleo: tipos, L1, single-flight, códecs y fachada Java
| ID | Tarea | Depende | Esf. | Pruebas |
|---|---|---|---|---|
| T-2.1 | Tipos públicos y de configuración (§5.2, §5.6: `ManagerConfig`, `CacheConfig`, `WireFormats`, `DelicateSmartCacheApi`, `ManagerHealth`, `CacheStats`, `ManagerStats`, eventos), excepciones y `ThirdPartyFailure` (D-36), `CacheEventSink`, `SmartCacheLogger` (interfaz con implementación no-op), relojes, `RandomSource` y puntos de inyección (`@InternalSmartCacheApi`), con todas las validaciones de §5.6. Incluye `SmartCacheLogger` público con opt-in (PLAN-DEFECT-028) y la sonda `cacheScopeActive` (PLAN-DEFECT-030). | T-R.2a | M | AT-MSG01 |
| T-2.2 | `LocalCache` (interfaz interna) + Caffeine sobre `L1Entry` (D-38): `maximumEntries` o `maximumWeight` con `Weigher` de Caffeine que lee `entry.weight`, `Expiry` por entrada (`expireAfterCreate`/`Update` = TTL de la entrada; **`expireAfterRead` = `currentDuration`**), `recordStats`, ticker del reloj monótono inyectado, `executor(Runnable::run)` y `cleanUp()` en pruebas. Pendiente movido desde T-R.2c1: en pruebas, el ticker de Caffeine se deriva de `testScheduler.timeSource` (§9.4); lo exige la prueba de expiración de L1 de T-5.2b. | T-2.1 | S | UT-LOCALCACHE |
| T-2.3 | `SingleFlight` (§6.3: `SupervisorJob`, `start = LAZY`, `putIfAbsent`, `invokeOnCompletion { remove(key, deferred) }`, mapeo `TimeoutCancellationException`→`LoaderTimeoutException`, sin herencia de contexto del llamador, D-11). | T-2.1 | M | UT-SINGLEFLIGHT |
| T-2.4 | Códecs base: `ByteArrayCodec`, `StringCodec(charset)` (ambos `formatId = OPAQUE`), `KeyCodecs`, `TypeRef`. | T-2.1 | S | UT-CODECS, AT-K11 |
| T-2.5 | Fachada Java (`AsyncSmartCache`, `AsyncSmartCacheManager`, `SmartCacheManagers.builder`/`ttlOnlyBuilder`, `AsyncSmartCacheManagerBuilder`, `@JvmStatic`, sobrecargas `java.time.Duration`) como adaptador sobre las interfaces Kotlin. El cableado de `SmartCacheManagers.builder` y `ttlOnlyBuilder` hacia el manager real se completa en T-5.1 (hasta entonces `build()` lanza `NotImplementedError` con `TODO("T-5.1")`); el *loader* Java se espera con `CompletionStage.await()` de kotlinx-coroutines, que cancela el `CompletableFuture` cuando la carga se cancela o vence (§5.1). | T-2.1 | M | — (movidas a T-5.1 y T-5.5, PLAN-DEFECT-012) |
| T-2.6 | **Perfiles y `CacheConfig` extendido** (§5.5, §5.6, DM-31): campos `profile`, `compressor`, `minCompressionSizeBytes`, `negativeCacheTtl`; precedencia explícito > perfil > `SIMPLE_JSON`; validaciones de §5.5 (b) y (c), expuestas como `CacheConfig.validate(registeredCompressors: Set<Int>)`; el manager la llama en `cache(...)` (T-5.1). Además, sobrecargas `java.time.Duration` de `l1Ttl`, `l2Ttl`, `loadTimeout` y `negativeCacheTtl` en `CacheConfig.Builder`: los setters con `kotlin.time.Duration` no son invocables desde Java por el *name mangling* (AT-J05). | T-2.1, T-2.2, T-2.5, T-2.7 | M | AT-PR01, PR03, PR04, PR05, PR06, UT-PROFILE, AT-N05 |
| T-2.7 | **Interfaz `Compressor`** y `OfficialCompressor` (§5.4): reglas de wireId y unicidad por manager, KDoc de contrato. | T-2.1, T-2.5 | S | AT-Z01, UT-COMPRESSOR-SPI |

### Fase 3 — SPI y testkit
| ID | Tarea | Depende | Esf. | Pruebas |
|---|---|---|---|---|
| T-3.1 | SPI `L2Store`, `InvalidationBus`, `BusListener`, `SetMode` (§5.6) con KDoc de contrato; AT-M03 se ejecuta sobre el SPI. | T-2.1 | S | — (AT-M03 re-ejecutada; DoD de §0.10) |
| T-3.2 | `InMemoryL2Store` (reloj inyectable, `IF_ABSENT`, `deleteByPrefix`) e `InMemoryBusHub` (varios buses; entrega también al emisor); *bindings* de contrato `InMemory`. | T-3.1, T-R.2a | M | CT-L2-IM, CT-BUS-IM |
| T-3.3 | `FaultyL2Store` / `FaultyBus`: retardo, fallo, descartar el *n*-ésimo mensaje, duplicar, reordenar, pausar/reanudar entrega, cortar/restaurar suscripción, inyectar un payload arbitrario (mensajes manipulados), ganchos de intercalado (INV-I1b, INV-I4b). Semántica sobre L2: `Fail` en toda operación (PLAN-DEFECT-029); `Pause` y `Hook` con filtro por operación y clave, y `Pause` como corrutina (PLAN-DEFECT-032). Pendientes movidos: confirmación del mantenedor de los parámetros de `FaultRule` (`Delay(millis)`, `Fail(message)`, `DropNth(n)`, `Duplicate(n)`, `Reorder(n)`) y de los resultados esperados por regla, aplicados como propuesta en PLAN-DEFECT-004 sin confirmación registrada. | T-3.2 | M | UT-FAULTY |

### Fase 4 — Protocolo de invalidación (cada componente emite sus propios eventos y actualiza `CacheStats`/`ManagerStats`)
| ID | Tarea | Depende | Esf. | Pruebas |
|---|---|---|---|---|
| T-4.1 | `WireCodec` (§7.3) con la gramática estricta, `sentAtEpochMillis` incluido; `decode` nunca lanza. | T-3.1, T-R.2b | S | AT-D11, UT-FUZZ-WIRE |
| T-4.2 | `InvalidationTracker` (§6.3) con contador por caché y por manager. | T-2.1, T-R.2b | S | UT-TRACKER |
| T-4.3 | `Envelope` (§7.2): escritura y lectura binaria y JSON de forma fija, `formatId`, seis resultados de lectura (`Valid`, `Negative`, `Absent`, `Expired`, `Corrupt`, `Unsupported`), límite de tamaño previo. Un sobre con bit 0 (COMPRESSED) y compresor registrado con ese `wireId` da `Valid` con `flags` y `compressorWireId` leídos de la cabecera, sin descomprimir ni validar el `uvarint` ni el tamaño declarado. Un sobre con bit 1 (ABSENT) da `Negative`: esa clasificación es de T-4.3. La caché de ausencias (L1/L2, `put`, invalidación, TTL) es de T-5.7b. Fuera de esta tarea: descompresión, umbral, `uvarint`, tamaño declarado, escáner de profundidad y semántica completa de flags y `compressorWireId` (T-5.7a) (PLAN-DEFECT-026). Pendientes movidos: alcance del bit 0 en la prueba de sobre con bit 0 (PLAN-DEFECT-026, punto 2): decidir si T-4.3 debe rechazar un `uvarint` malformado o un `wireId` no registrado (hoy el caso de `wireId` no registrado no tiene dueña explícita); decisión del mantenedor. | T-2.1, T-R.2b | S | UT-ENVELOPE, AT-S04, UT-FUZZ-ENVELOPE |
| T-4.4 | `InvalidationPublisher` (§6.3): cola, emisor único, agrupación, `publishTimeout`, `sentAtEpochMillis`, `lastAssignedSequence()`, `enqueue`/`enqueueAll`, resultados `Confirmed`/`NotConfirmed`, desbordamiento por caché, clave > `MAX_KEY_BYTES`. | T-4.1, T-3.2, T-3.3 | M | UT-PUBLISHER, AT-D10, INV-I5 |
| T-4.5 | `HeartbeatEmitter` con `RandomSource`. | T-4.4 | S | AT-D09 |
| T-4.6a | ⚠ `InvalidationCoordinator` (actor único; `onMessage`; huecos y episodios; mensajes propios y ajenos; comprobaciones de D-37; tope `MAX_KNOWN_ORIGINS`; `schemaSyncWorker`; rama `ALL_CACHES` y log de auditoría de `INVALIDATE_ALL`); ADR-011 (sin *keyspace notifications*) y ADR-017 (hueco aislado y episodios, DM-15, D-19). Sin prueba propia de `ALL_CACHES`, del log de auditoría ni de `MAX_KNOWN_ORIGINS` en esta tarea: están en UT-COORDINATOR, de T-4.6b (PLAN-DEFECT-024). Pendiente movido desde T-R.2c1: los valores por defecto de `gapEpisodesBeforeDegrading` (3) y `heartbeatInterval` (5 s) fijan el espaciado de la prueba de degradación de T-5.2b (los huecos se separan más que `gapEpisodeWindow` y caben en `gapWindow`); si cambian, recalcularlo. | T-4.2, T-4.3, T-4.5, T-3.3 | L | AT-D05, AT-D15, AT-D16, AT-D18, AT-D19, AT-D19b, INV-I3 |
| T-4.6b | ⚠ `InvalidationCoordinator`, fase de salud: silencio y *watchdog*, degradación, recuperación con histéresis y arranque con *loopback*. Depende de la máquina de estados de T-4.6a. Recibe AT-D17, AT-D22, INV-I10 y UT-COORDINATOR desde T-4.6a (PLAN-DEFECT-024). | T-4.6a | M | AT-D06, AT-D07, AT-D08, AT-D17, AT-D22, INV-I4, INV-I10, UT-COORDINATOR |

**Punto de control de calendario**: si T-4.6a y T-4.6b consumen más de 5 días de trabajo, el mantenedor reestima (R-32) y decide si activa el orden de recorte de §11.1.

### Fase 5 — Manager, lectura y escritura con L2
| ID | Tarea | Depende | Esf. | Pruebas |
|---|---|---|---|---|
| T-5.1 | `SmartCacheManager`: fábricas `smartCacheManager` y `ttlOnlyCacheManager` (esta última sin cablear canal hasta T-5.8), `keyPrefix` obligatorio, máquina de estados NEW/STARTED/CLOSED, registro de cachés (nombre duplicado), `health`, `stats()`, `onClose`, cierre idempotente, cableado coordinador+publisher+heartbeat, log INFO de arranque. Carga de `SmartCacheSettings` desde `SMARTCACHE_CONFIG` (DM-44): claves cerradas, `invalidation.mode` y su confirmación, compresores; `SmartCacheSettings.load()` y su sobrecarga inyectable (PLAN-DEFECT-028); `ManagerTestHooks` y su entrada en el builder (PLAN-DEFECT-030). Pendientes movidos: formato del valor `compressors.<wireId>` para compresores propios y firma `smartCacheManager(settings, keyPrefix)` (PLAN-DEFECT-014, puntos 2 y 4); PLAN-DEFECT-014 los asigna a esta tarea. Decisión ya tomada (PLAN-DEFECT-033, punto 2, opción A): `SmartCacheSettings.load()` lanza `IllegalArgumentException` que nombra `SMARTCACHE_CONFIG` si la variable no está definida y la misma excepción, sin mostrar la ruta, si el archivo no existe; la implementa esta tarea. | T-4.6b, T-2.5, T-2.6, T-2.7, T-3.2, T-R.2c1 | M | AT-C02, C03, AT-CFG01, AT-CFG02, AT-CFG03, INV-I7, AT-PR02, AT-J05 |
| T-5.2a | ⚠ **Pasarela de L2 y lectura de sobres** (§6.3: `L2Gateway`, `readL2OrMiss`, `decodeOutcome`, `writeL2`; INV-I8): cortacircuitos como gancho, errores de L2 según `ReadFailurePolicy`, sobres reparados (`Corrupt`) y no pisados (`Unsupported`). | T-5.1, T-2.4, T-3.3, T-R.2c1 | M | AT-K15, AT-K17, AT-K18, AT-D01, AT-D12, INV-I8 |
| T-5.2b | ⚠ **Carga, *single-flight*, tickets y L1** (§6.3: `get(key, loader)`, `loadAndStore`, `populateIfStillValid`; INV-I1, I1b, I4b, I6): `loadTimeout`, `maxValueBytes`, jitter con `RandomSource`, `PopulateSkipped`, retirada de cargas en vuelo al invalidar (G4). Pendientes movidos desde T-R.2c1: confirmar el `yield()` tras publicar en las dos pruebas de intercalado entre la validación del ticket y el `put`; desviación respecto a PLAN-DEFECT-032 (E, «solo L1») y a la fila de aceptación: la prueba de degradación afirma además el evento `PopulateSkipped` de motivo `DEGRADED` y las estadísticas de transiciones y episodios, para que no pase por un simple ticket anulado (revisión del PR #31). Decisión del mantenedor: ampliar E y la fila, o reducir la prueba a L1. | T-5.2a, T-2.2, T-2.3, T-R.2c1 | L | AT-K01, AT-K03, AT-K04, AT-K05, AT-K06, AT-K07, AT-K08, AT-K12, AT-K13, AT-K14, AT-K20, INV-I1b, INV-I4b, INV-I6 |
| T-5.3 | **Ruta de escritura** (§6.3): `put` (validación de `ttl`, `writeFailurePolicy`, evict antes y después del `SET` y en `finally` con `NonCancellable`), `invalidate`, `invalidateAll` (`@DelicateSmartCacheApi`, aviso previo y posterior, `invalidateAllTimeout`), semántica de fallo §6.4, `asBlocking()`. | T-5.2a, T-5.2b, T-3.3, T-R.2c2 | M | AT-D02, D03, D04, D13, D14, D20, D21, AT-K09, K10, K16, AT-K19, AT-S03, AT-C04, AT-TY04, INV-I1, INV-I2 |
| T-5.4 | `effectiveSchemaVersion` (D-34) y propagación entre versiones (INV-I9), `schemaSyncWorker` integrado. ADR-012. | T-5.3, T-3.3, T-2.6, T-2.7 | M | AT-S05, S06, S08, INV-I9 |
| T-5.5 | Aceptación Java sobre el stack completo. Pendientes movidos: decidir si se añade al Anexo A el adaptador `AsyncSmartCache` sobre `SmartCache` (opción 3 de PLAN-DEFECT-012); si se añade, las pruebas Java que hoy usan dobles de `RedStubs` pueden volver a `FakeSmartCache`. | T-5.3 | S | AT-J01, J03, J04, J06, J07, J08, UT-JAVA-FACADE |
| T-5.6 | Estabilidad: `scripts/flaky-check.sh` sobre INV-*, AT-D*, AT-K06/K07; activar `-Werror`. | T-5.4, T-5.5 | S | `FLAKY_CHECK_RUNS` ejecuciones verdes (salida resumida en el PR) |
| T-5.7a | ⚠ **Sobre con compresión y profundidad JSON** (§6.7.2, §7.2): flags y `compressorWireId`, compresión con umbral y ganancia mínima, `uvarint` acotado, tamaño declarado validado antes de descomprimir, escáner de profundidad, sobre JSON de forma fija. | T-5.3, T-2.6, T-2.7, T-4.3, T-R.2c2 | L | AT-O09, AT-Z02, AT-Z03, AT-Z04, AT-Z05, AT-Z08, AT-Z09, AT-E01, AT-E02, AT-E03, AT-E04, AT-E05, UT-ENVELOPE-EXT, UT-FUZZ-JSONDEPTH |
| T-5.7b | ⚠ **Caché de ausencias** (§6.7.1): `ABSENT` en L2 y en L1 construidas a partir del resultado `Negative` que ya clasifica T-4.3, `put` que sustituye ausencias, invalidación de ausencias y TTL de ausencia. | T-5.7a, T-R.2c2 | S | AT-N01, AT-N02, AT-N03, AT-N04, AT-N06 |
| T-5.8 | **Modo `TTL_ONLY`** (§6.7.4, §5.6): `ttlOnlyCacheManager`/`ttlOnlyBuilder`, ausencia de setters de canal en el builder (AT-T03), coordinador y heartbeat sin crear, log INFO del modo. ADR-023. | T-5.1, T-2.6, T-R.2c2 | S | AT-T01, T02, T03 |
| T-5.9 | **Cortacircuitos de L2** (§6.8, DM-39): estados, *backoff*, sonda única, eventos `L2CircuitOpened`/`L2CircuitClosed`, `ManagerStats.l2CircuitOpen`/`l2ShortCircuited`, integración en `L2Gateway`. ADR-025. Pendientes movidos: caso de `maximumWeight` sin `weigher` en la prueba de configuración de caché (PLAN-DEFECT-015, opción 1: a, b o c); sin decisión del mantenedor, el caso no se escribe en Kotlin. | T-5.3, T-5.4, T-3.3, T-R.2c2 | M | UT-BREAKER, AT-B01, B02, AT-C01 |

### Fase 6 — Módulo Valkey (requiere ADR-001, ADR-002, ADR-005)
| ID | Tarea | Depende | Esf. | Pruebas |
|---|---|---|---|---|
| T-6.1 | Puerto `ValkeyCommands` (§5.6), `ScanCursor`/`ScanPage`, `ValkeyClientFactory` y `ValkeyClientSettings` (internos); en `...valkey.glide`: `GlideStandaloneCommands`, `GlideClusterCommands` y `GlideClientFactory` (en total ≤ `GLIDE_BOUNDARY_MAX_LINES`, sin ramas por tipo de cliente ni bucles); `FakeValkeyCommands` en pruebas. | T-3.1, S-1, S-2, S-4 | M | AD-01 |
| T-6.2 | `ValkeyL2Store`: `SET PX NX`, `UNLINK`, `deleteByPrefix` con el bucle de `scanPage` y lotes de `SCAN_BATCH_SIZE` (en cluster, el cursor de cluster recorre todos los primarios). **En cluster, `UNLINK` con claves de slots distintos falla con `CROSSSLOT` si se envía al servidor sin agrupar**: el lote se envía con el cliente de cluster de GLIDE, que lo reparte por slot (V-28 G3, DM-35, AD-17); mapeo de errores a excepción del SPI. | T-6.1, S-1 | M | AD-02, AD-03, AD-04, AD-17, CT-L2-VK |
| T-6.3a | ⚠ `ValkeyInvalidationBus`, lectura: suscripción según ADR-002; bucle con `tryNextMessage()` (no bloqueante, DM-34); espera con `POLL_IDLE_DELAY_*` y `POLL_ERROR_BACKOFF_*`; descarte de payloads de más de `MAX_WIRE_MESSAGE_BYTES`; WARN por `POLL_BACKLOG_WARN_THRESHOLD`. | T-6.1, S-2 | M | AD-05, AD-05b, AT-V01 |
| T-6.3b | ⚠ `ValkeyInvalidationBus`, publicación y cierre: `publish` con una sola publicación en vuelo (V-28 G6); `close()` activa la parada, espera a que el bucle termine y después cierra el cliente suscriptor (AD-18). | T-6.3a, S-2 | M | AD-06, AD-18, CT-BUS-VK |
| T-6.4 | `ValkeyConnection.builder()` interno (la configuración viene del archivo, DM-44; DM-20: TLS por defecto, credenciales obligatorias, `insecureForLocalDevelopment()`, validaciones y WARN), `refreshClientPassword`, `fromClients` (selección de adaptador por tipo), propiedad y cierre sobre `ValkeyClientFactory`; `smartCacheManager(connection)` registra el cierre. Las pruebas usan dobles de la fábrica; ninguna prueba carga la nativa (D-8). Un fallo de conexión llega como `ExecutionException` con `ClosingException` (V-28 G11, tras ~2,4 s); se mapea a `L2UnavailableException` en el arranque y en las operaciones. ADR-029. | T-6.2, T-6.3b, T-5.1 | M | AD-07, AD-19, AD-19d |
| T-6.5 | **Verificación manual contra Valkey real (TLS y *failover*)**: desde `spikes/`, (a) `ValkeyConnection.builder()` con TLS contra un Valkey con certificado válido para las raíces de ADR-001 (c): conecta; con un certificado no confiable: falla con `L2UnavailableException`; (b) `refreshClientPassword` sobre una conexión viva; (c) *failover* de un primario en cluster con carga y verificación de G1 (c). Obligatorio antes de cada release y tras subir la versión de Glide. | T-6.4, S-0, S-1, S-2 | M | ADR-016 con comandos y salida de (a), (b) y (c) |
| T-6.6 | **Contrato real en CI (DM-41)**: `scripts/ci/start-valkey.sh` (descarga el tarball fuente de `VALKEY_VERSION_FOR_CI`, verifica su SHA-256 fijado en el script, compila con `make` (con `BUILD_TLS=yes` y un certificado de prueba generado por `scripts/ci/` para CT-TLS-VKR), cachea el binario con `actions/cache` (el script verifica el SHA-256 del binario tras restaurarlo), arranca un standalone y un cluster de 3 primarios en puertos locales y crea el usuario ACL de la plantilla validada en S-2 (d) y registrada en ADR-002); *source set* `contractTest` en valkey con `CT-L2-VKR`, `CT-BUS-VKR` y `CT-ACL-VKR`; job `contract-valkey` en `ci.yml`, requerido en PRs que cambian `smart-cache-valkey/`, `gradle/libs.versions.toml` o `scripts/ci/`, y ejecutado cada noche sobre `main`. ADR-026. | T-6.4, T-0.9, S-2 | M | CT-L2-VKR, CT-BUS-VKR, CT-ACL-VKR, CT-TLS-VKR, AT-OS14 |

### Fase 7 — Integración entre capas propias (fakes del testkit)
| ID | Tarea | Depende | Esf. | Pruebas |
|---|---|---|---|---|
| T-7.1 | Multi-instancia con `InMemoryBusHub` e `InMemoryL2Store`; aislamiento por `keyPrefix`. | T-5.4, T-R.2d | M | IT-01, IT-02, IT-10 |
| T-7.2 | Escenarios de fallo con `Faulty*`: pérdida de mensajes, canal cortado, L2 caído y recuperado (con cortacircuitos), cola desbordada. | T-7.1, T-3.3, T-5.9 | M | IT-03, IT-04, IT-05, IT-06, IT-11 |
| T-7.3 | Despliegue gradual con dos `schemaVersion` y con cambio de perfil (códec o compresor). | T-7.1, T-5.7b | S | IT-07, IT-09 |
| T-7.4 | Estrés determinista en tiempo virtual y estrés multi-hilo real; `flaky-check.sh` sobre IT-01…IT-11. | T-7.1, T-7.2, T-7.3 | M | IT-08, IT-12 |

### Fase 8 — Códecs de formato y compresión
| ID | Tarea | Depende | Esf. | Pruebas |
|---|---|---|---|---|
| T-8.1 | `smart-cache-jackson2`: `jsonCodec<T>()`, `Jackson2Codecs.json` (`formatId = JSON`), mapper por defecto sin *default typing* y con `FAIL_ON_UNKNOWN_PROPERTIES = true`, causas saneadas (D-36), `compileOnly` + POM *provided* con versión mínima; `testWithMinimumVersion`/`testWithLatest`; ADR-015; las funciones `inline reified` delegan en `@PublishedApi internal` para no hornear en el consumidor tipos fuera de la lista cerrada de M-4. | T-5.3, T-2.4 | M | AD-08, AT-K02, AT-J02, AT-S02, AT-S10a |
| T-8.2 | `smart-cache-jackson3` (`tools.jackson`, Java 17), mismas reglas que T-8.1. | T-5.3, T-2.4 | M | AD-08b, AT-K02b, AT-J02b, AT-S02b, AT-S10b |
| T-8.4 | `smart-cache-kotlinx`: `KotlinxJsonCodec` (`formatId = JSON`), `KotlinxProtobufCodec` (`formatId = PROTOBUF`), `KotlinxFormat` y la fábrica `cache<K, V>(name, profile, format)` (`inline reified`); validación recursiva del descriptor (§5.4); causas saneadas; dependencias `api` `kotlinx-serialization-json` y `kotlinx-serialization-protobuf` 1.11.0 (V-26); `docs/codec-kotlinx.md` con las reglas de evolución de §5.4; ejemplo de consumidor en `examples/` (solo compila). ADR-019. | T-2.4, T-5.3, T-2.6 | M | AT-P01, P02, P03, P04, P05, P06, AT-TY01, TY02, TY03, TY05, TY06, TY08, TY09, AT-S10c |
| T-8.5 | `smart-cache-compression`: `Lz4.compressor()` (`OfficialCompressor`, wireId 1, §5.4); dependencia `implementation` (V-23); WARN único si no es JNI (§6.7.5); job `compression-musl` en `ci.yml` (contenedor `eclipse-temurin:21-alpine`, ejecuta `:smart-cache-compression:test`); resultados de S-5 y S-6 en ADR-020. | T-2.7, T-5.7a, S-5, S-6, T-0.9 | M | AD-14, AT-Z06, AT-OS15 |

(T-8.3, `smart-cache-gson`, no existe en 0.1.0: DM-40.)

### Fase 9 — Observabilidad y calibración
| ID | Tarea | Depende | Esf. | Pruebas |
|---|---|---|---|---|
| T-9.1 | Verificación transversal de eventos y estadísticas (`CacheEventSink`, `CacheStats`, `ManagerStats`), `MetricCatalog` completo de §8.2 + `MetricCatalogContract`, `SmartCacheLogger` con política de privacidad y registros de auditoría (§8.1); ADR-003 y ADR-024. | T-5.3, T-3.3, T-5.9, T-R.2d | M | AT-O01, AT-O02, AT-S07 |
| T-9.2 | `smart-cache-opentelemetry`: instrumentos observables sobre `CacheStats`/`ManagerStats` con el catálogo completo + spans opcionales (apagados por defecto). | T-9.1 | M | AT-O03, O05a, O06a, O07, O08a, AD-10 |
| T-9.5 | **Calibración** con el código completo: fijar `CORE_JAR_MAX_BYTES`, `JAR_BUDGET_MARGIN`, `KOVER_MIN_BRANCH_PERCENT` (con un mínimo de 75); incluir `koverVerify` en `build`; calibrar el umbral de compresión de los perfiles con la regla de §6.7.3 (ADR-021); reconciliar `DEFAULT_L2_REQUEST_TIMEOUT` y `DEFAULT_PUBLISH_TIMEOUT` con los datos de S-3 (ADR-003b). | T-9.1, T-8.1, T-8.2, T-8.4, T-8.5, T-5.7b, T-5.8, T-6.4, T-6.6, T-9.2, T-7.4, S-3 | S | AT-M08b, AT-COV01, AT-Z07 |

(T-9.3 y T-9.4, Micrometer, no existen en 0.1.0: DM-40.)

### Fase 10 — Documentación y ejemplos
| ID | Tarea | Depende | Esf. | Aceptación |
|---|---|---|---|---|
| T-10.1 | `README.md` (**en inglés**, DM-17): qué es, camino feliz Kotlin y Java con marcadores de *snippet*, variante de producción (TLS, credenciales por entorno, `keyPrefix`), garantías (G1–G5), comparación con Redisson, JetCache y starters de Spring Caffeine+Redis **incluyendo cuándo no usar smart-cache**; cada afirmación sobre otros proyectos lleva enlace a su documentación y fecha de consulta; limitaciones (consistencia eventual, pérdida de pub/sub, carrera cache-aside, *failover* de Valkey (G1 c), comportamiento con Valkey caído (cortacircuitos y L1 sin poblar en `DEGRADED`), `invalidateAll` O(keyspace), caché de ausencias y su límite (§6.7.1), modo `TTL_ONLY` (staleness hasta `l1Ttl`), mensajes del canal sin firma (G5), datos en claro en Valkey, coste de CPU de la compresión, límite de surrogates en PROTOBUF, valores inmutables), aviso de `kotlin-stdlib`, aclaración de nombre (R-14), aviso de marca (V-15), contrato "invalidate después del commit". | T-9.5 | M | AT-OS04, AT-TY07 |
| T-10.2 | `docs/consistency.md` (cómo elegir `l1Ttl`; G1–G5) y `docs/operations.md` con estas secciones, en este orden: (1) modelo de amenazas (copia de §7.4); (2) matriz de despliegue seguro (desarrollo: `insecureForLocalDevelopment()`; producción: *builder* con TLS y credenciales; avanzado: `fromClients` con TLS, CA propia o mTLS configurados en GLIDE); (3) credenciales y rotación (`refreshClientPassword`; nunca en código ni logs); (4) plantilla ACL por servicio verificada por CT-ACL-VKR y ADR-002 (claves `~{keyPrefix}:*`, canal `&{keyPrefix}:inv`, comandos mínimos), con la advertencia de V-30 (`SELECT` no aísla el pub/sub); (5) datos sensibles y persistencia (RDB/AOF, cifrado de disco, copias); (6) coste del *heartbeat* y de `PUBLISH` en cluster; (7) cortacircuitos y comportamiento con Valkey caído; (8) métricas y alertas recomendadas (`smartcache.degraded`, `smartcache.messages.ignored`, `smartcache.codec.errors`, `smartcache.l2.circuit.open`); (9) despliegue gradual (`effectiveSchemaVersion`, `invalidateAll` por versión); (10) dimensionado (peso, `maxValueBytes`, `proto-max-bulk-len` de Valkey, `java.io.tmpdir` ejecutable para las nativas de GLIDE y lz4-java); (11) *failover* y `WAIT`; (12) límites de carga: qué acota la librería (colas de `PUBLISH_QUEUE_CAPACITY`, `COORDINATOR_QUEUE_CAPACITY` y `SCHEMA_SYNC_QUEUE_CAPACITY`, *single-flight* por clave, cortacircuitos) y qué debe acotar el operador (frecuencia de `invalidateAll` en su código, `maxclients` y límites de red de Valkey; la librería **no** limita la tasa por clave ni por cliente en 0.1.0). | T-9.5, S-2 | M | AT-S09; enlaces válidos |
| T-10.3 | KDoc/Javadoc **en inglés** de toda la API pública; generación con la tarea `javadoc` (Dokka no adoptada, DM-3). El KDoc de Kotlin se verifica con AT-DOC01 (el javadoc de Gradle no lo lee). | T-9.5 | M | AT-DOC01; `explicitApi` sin avisos; `javadoc` sin avisos de documentación faltante |
| T-10.4 | `examples/` (Vert.x, Ktor, Spring, Java puro y la variante de producción de §5.5): solo compilan; no se publican, no tienen pruebas propias y no son adaptadores de 0.1.0 (§1.3). | T-9.5 | S | AT-K21, AT-CFG04; `./gradlew :examples:compileAll` en CI |

### Fase 11 — Publicación (los secretos y credenciales los aporta el mantenedor; el plan **no** los crea ni los guarda)
| ID | Tarea | Depende | Esf. | Aceptación |
|---|---|---|---|---|
| T-11.2 | `release.yml` por tag `vX.Y.Z` **sin secretos** (D-41, DM-42): compila, ejecuta `build` y los contratos reales, genera los artefactos de publicación sin firmar (JAR, *sources*, *javadoc*, POM, BOM), el SBOM CycloneDX por módulo publicado (plugin CycloneDX, ADR-028) y el archivo `SHA256SUMS`; emite la **atestación de procedencia** en un job `attest` con `needs: build`, que descarga los artefactos y `SHA256SUMS`, verifica los SHA-256 y atesta con `actions/attest-build-provenance` fijada por SHA (permisos del job `attest`: `id-token: write`, `attestations: write`; el job `build` solo `contents: read`, sin token OIDC); sube todo como artefacto del workflow; no publica. `CHANGELOG.md`. | T-10.3 | M | AT-OS11; el tag `v0.1.0-rc1` produce artefactos, SBOM y atestación verificables |
| T-11.1 | ⚠ **Procedimiento de publicación manual** en Maven Central (D-41) documentado en ADR-018 y ejecutado con `v0.1.0-rc1` como ensayo: (1) descargar los artefactos del workflow del tag; (2) `gh attestation verify <archivo> --repo <owner>/smart-cache --signer-workflow <owner>/smart-cache/.github/workflows/release.yml --source-ref refs/tags/vX.Y.Z` sobre cada archivo, y `sha256sum -c SHA256SUMS`; (3) firmar cada archivo con GPG (`.asc`) en la máquina del mantenedor con la subclave de firma guardada en llave hardware; (4) generar `.md5`/`.sha1` si el Portal los exige (V-14); (5) empaquetar el *bundle* y subirlo al Central Portal; (6) comprobar la publicación. La huella de la clave pública va en `SECURITY.md`; el certificado de revocación se guarda fuera de línea. Resolver V-14. | T-11.2 | L | ADR-018 Aceptado con la salida del ensayo `rc1`; `./gradlew publishToMavenLocal` genera todos los artefactos y el POM (AT-M10 re-ejecutada; DoD de §0.10) |
| T-11.3 | Lista de cierre de 0.1.0: `verifyNoRedLeft`, `koverVerify`, ADR requeridos aceptados (incluido ADR-016 de T-6.5), riesgos de RISKS.md revisados (ninguno en estado Abierto sin decisión), AT-OS03, AT-OS09 y AT-OS14 vigentes, job `contract-valkey` verde en el commit del tag. | T-11.1, T-6.5, T-10.1, T-10.2, T-10.4 | S | Todas las casillas marcadas en el PR |
| T-11.4 | Publicar `0.1.0` con el procedimiento de T-11.1 y validar el consumo desde un proyecto vacío (Kotlin y Java) en las plataformas disponibles; las demás se declaran no probadas. | T-11.3 | S | Proyecto consumidor compila y pasa el camino feliz |

### 11.1 Dependencias, recortes y estimación
Re-ejecuciones de AT-M03 (y del AT-M10 positivo) por módulo: T-3.2, T-6.1, T-8.1, T-8.2, T-8.4, T-8.5 y T-9.2.
```
F0 ─┬─► F1 (spikes) ──────────────────────────────────┐
    └─► FR ─► F2 ─► F3 ─► F4 ─► F5 ─┬─► F7 ───────────┼─► F9 ─► F10 ─► F11
                          └─► F6 ◄──┘(requiere F1)     ├─► F8 ────┘
```
F6 depende de T-3.1 y de los ADR de F1; F7, F8 y F9 dependen de F5; F9 (T-9.5) depende además de F6, F7 y F8. **Ya recortado (DM-40)**: Gson, Micrometer y Zstd. **Orden de recorte adicional** por presión de tiempo, solo con decisión del mantenedor registrada en ADR: (1) spans de OpenTelemetry (parte de T-9.2; las métricas se mantienen) → (2) `smart-cache-jackson3` (T-8.2). **Nunca se recortan** Protobuf (T-8.4), LZ4, perfiles, caché de ausencias, `TTL_ONLY`, cortacircuitos, conexión segura, contrato real en CI, SBOM ni atestación.
**Estimación**: la suma nominal de las filas de este plan (S = 0,5; M = 1; L = 2,5) es de **72 días-persona** (77 filas tras dividir T-4.6, T-5.2, T-5.7, T-6.3 y T-R.2c). Con el factor de calibración `ESTIMATION_CALIBRATION_FACTOR` = 1,7 (revisión de 2026-12-10: la suma nominal no incluye revisión, imprevistos, espera de decisiones ni la carga de proceso de los ADR), la estimación de planificación es **≈ 122 días-persona**. Se reestima con datos reales al cerrar las Fases 2 y 5 y en el punto de control de T-4.6 (R-32).

---

### 11.2 Anexo A — Símbolos de prueba (T-R.1)
Cada símbolo que usan las pruebas tiene aquí su firma mínima normativa y quién lo implementa. T-R.1 crea estos símbolos con cuerpo `TODO("<Implementa>")` (la tarea de la última columna; ver §9.3 para cómo `verifyRedIsRed` valida ese `TODO`). Si una prueba necesita un símbolo que no está en este anexo, es un defecto del plan: el ejecutor se detiene (§0.11) y se añade aquí antes de escribir la prueba.

| Símbolo | Módulo · paquete | Tipo | Firma mínima | Implementa |
|---|---|---|---|---|
| `UserDto` | core · testFixtures | data class | `data class UserDto(val id: String, val name: String)` | T-R.1 |
| `TestConstants` | core · testFixtures | object | `TEST_CALLER_COUNT = 1_000`, `TEST_OPERATION_COUNT = 10_000`, `TEST_RANDOM_SEED = 42L`, `TEST_FAILURE_COUNT = 3` | T-R.1 |
| `FakeSourceOfTruth<K, V>` | core · testFixtures | clase | `suspend fun find(key: K): V?`; `fun respond(key: K, action: SourceAction<V>)`; `val invocations: Map<K, Int>` | T-5.2b (PLAN-DEFECT-010: cuerpos pendientes; el comportamiento de `Delay` no está definido) |
| `SourceAction<V>` | core · testFixtures | sealed | `Value(v: V)`, `Null`, `Fail(e: Throwable)`, `Delay(d: Duration)` | T-R.1 |
| `SeededRandomSource` | core · testFixtures | clase | `class SeededRandomSource(seed: Long) : RandomSource` (usa `kotlin.random.Random(seed)`) | T-R.1 |
| `TestJsonStringCodec` | core · testFixtures | clase | `Codec<String>` con `formatId = WireFormats.JSON`: `encode` produce la cadena como literal JSON (con comillas y escapes `\"` y `\\`), `decode` la inversa; solo para pruebas del sobre JSON en core (AT-E01, AT-E03) | T-R.1 |
| `FakeSmartCache<K, V>` | core · testFixtures | clase | implementa `SmartCache<K, V>` registrando llamadas y cancelaciones (AT-J06, AT-J07) | T-2.5 (PLAN-DEFECT-010) |
| `assertThrowsSuspend<T>` | core · testFixtures | función | `suspend inline fun <reified T : Throwable> assertThrowsSuspend(noinline block: suspend () -> Unit): T` | T-R.2a (PLAN-DEFECT-010) |
| `internalOverrides` (propiedad `manager.internalOverrides`) | core · internal (`@InternalSmartCacheApi`) | clase | `fun clearLocalCaches()`; `fun setPublishQueueCapacity(n: Int)`; `fun setSchemaSyncQueueCapacity(n: Int)`; sondas: `fun l1Contains(cacheName: String, key: String): Boolean`, `fun l1Size(cacheName: String): Long`, `fun inFlightLoadCount(): Int`, `fun publishOverflowCount(): Long`; `fun cacheScopeActive(cacheName: String): Boolean` (sonda del `cacheScope` de la caché, PLAN-DEFECT-030, INV-I6); expuesta como `manager.internalOverrides` | T-2.1 |
| `CacheEventSink` | core · internal | fun interface | `fun emit(event: CacheEvent)` | T-2.1 |
| `WallClock` / `MonotonicClock` | core · internal | interfaces | `fun nowEpochMillis(): Long`; `fun nowNanos(): Long` | T-2.1 |
| `RandomSource` | core · internal | fun interface | `fun nextSymmetric(ratio: Double): Double` (uniforme en `[-ratio, +ratio]`) | T-2.1 |
| `ThirdPartyFailure` | core · internal | clase | `class ThirdPartyFailure(original: Throwable) : RuntimeException(original.javaClass.name)`; copia el *stack trace* de `original`; sin `cause` (D-36) | T-2.1 |
| `WireFormats`, `DelicateSmartCacheApi`, `WriteFailurePolicy`, `ManagerStats` | core · api | object, anotación, enum, data class | §5.2, §5.6 | T-2.1 |
| `SmartCacheLogger` | core · internal (`@InternalSmartCacheApi`: público con opt-in, PLAN-DEFECT-028) | interface | `fun info(message: String)`; `fun warn(message: String)`; `fun debug(message: String)`; implementación no-op por defecto (`SmartCacheLogger.NOOP`) | T-2.1 (interfaz); T-9.1 completa la política de privacidad |
| `SmartCacheSettings` | core · api | clase con *companion* | `SmartCacheSettings.load(): SmartCacheSettings` (camino feliz, §5.5: ruta de `SMARTCACHE_CONFIG` del entorno del proceso; si la variable no está definida, lanza `IllegalArgumentException` que nombra `SMARTCACHE_CONFIG`, y si el archivo no existe, la misma excepción sin mostrar la ruta; PLAN-DEFECT-033, punto 2, opción A); `@InternalSmartCacheApi` `SmartCacheSettings.load(path: Path, environment: (String) -> String? = System::getenv, logger: SmartCacheLogger = SmartCacheLogger.NOOP): SmartCacheSettings` (PLAN-DEFECT-028: ruta, entorno y registro inyectables; DM-44) | T-5.1 |
| `ManagerTestHooks` | core · internal (`@InternalSmartCacheApi`) | clase | `class ManagerTestHooks(dispatcher: CoroutineDispatcher, wallClock: WallClock, monotonicClock: MonotonicClock, randomSource: RandomSource)`; entrada `PubSubManagerConfig.Builder.testHooks(hooks: ManagerTestHooks)` (`@InternalSmartCacheApi`). El *dispatcher* es el del *scope* de la caché y del manager (PLAN §9.4; PLAN-DEFECT-030). Forma de entrada confirmada (PLAN-DEFECT-033, punto 3, opción A) | T-5.1 |
| `Weigher<K, V>` | core · api | fun interface | `fun weigh(key: K, value: V): Int` | T-2.2 |
| `L1Entry` | core · internal | data class | `L1Entry(value: Any, weight: Int)`; `object ABSENT` | T-2.2 |
| `BlockingSmartCache<K, V>` | core · api | interface | bloqueante equivalente a §5.2 | T-5.3 |
| `AsyncSmartCacheManager`, `AsyncSmartCache<K, V>`, `SmartCacheManagers`, `AsyncSmartCacheManagerBuilder` | core · api.java | interfaces, fábrica y builder | §5.3 | T-2.5 |
| `OfficialCompressor` | core · internal | interfaz marcadora | `interface OfficialCompressor : Compressor` | T-2.7 |
| `CompressorRegistry` | core · internal | objeto | `object CompressorRegistry { fun register(compressors: List<Compressor>): Map<Int, Compressor> }`: `IllegalArgumentException` si wireId ∉ 3..255 (1 solo con `OfficialCompressor`) o si se repite (PLAN-DEFECT-014) | T-2.7 |
| `L2Store`, `SetMode`, `InvalidationBus`, `BusListener` | core · spi | interfaces | §5.6 | T-3.1 |
| `Ticket` | core · internal | data class | `Ticket(cacheName: String, stripeIndex: Int, stripeValue: Long, cacheValue: Long, managerValue: Long)` | T-4.2 |
| `InvalidationTracker` | core · internal | clase | `issueTicket(cacheName, encodedKey): Ticket`; `isTicketValid(ticket): Boolean`; `markKeyInvalidated(cacheName, encodedKey)`; `markCacheInvalidated(cacheName)`; `markAllInvalidated()`; `registerCache(cacheName)` | T-4.2 |
| `Envelope`, `EnvelopeReadResult`, `EnvelopeWrite`, `DecodeOutcome` | core · internal | objeto y sealed | `Envelope.write(expiresAt: Long, codecBytes: ByteArray, formatId: Int, compressor: Compressor?, minCompressionSizeBytes: Int, absent: Boolean): EnvelopeWrite` con `Written(bytes, compressed)` \| `CompressionFailed(bytes)`; `Envelope.read(bytes: ByteArray?, codecFormatId: Int, maxValueBytes: Int, compressors: Map<Int, Compressor>, nowEpochMillis: Long): EnvelopeReadResult` con `Valid(payload, remaining, flags, compressorWireId, remainingTime: Duration)` (`remainingTime` = `expiresAt` − `nowEpochMillis`; `Duration.INFINITE` si `expiresAt` = 0; PLAN-DEFECT-018), `Negative(remaining)`, `Absent`, `Expired`, `Corrupt(reason)`, `Unsupported(reason)` (§7.2); `decodeOutcome(readResult): DecodeOutcome` con `Value(v)` \| `Corrupt(reason)` \| `Unsupported(reason)` (§6.7.2) | T-4.3 (escritura, lectura, bits 0 y 1 en cabecera, seis resultados); compresión y profundidad: T-5.7a; caché de ausencias: T-5.7b |
| `WireCodec`, `WireMessage` | core · internal | objeto y data class | `encode(message: WireMessage): ByteArray`; `decode(bytes: ByteArray): WireDecodeResult` (`Ok(message)` \| `Ignored(reason)`); `WireMessage(type, originId: UUID, sequence: Long, sentAtEpochMillis: Long, cacheName: String, schemaVersion: String, keys: List<String>)` | T-4.1 |
| `InvalidationPublisher` | core · internal | clase | constructor `InvalidationPublisher(scope: CoroutineScope, bus: InvalidationBus, originId: UUID, wallClock: WallClock, monotonicClock: MonotonicClock, queueCapacity: Int = PUBLISH_QUEUE_CAPACITY, publishTimeout: Duration = DEFAULT_PUBLISH_TIMEOUT)` (PLAN-DEFECT-017, PLAN-DEFECT-020; `eventSink: CacheEventSink`); `enqueue(cacheName, effectiveSchemaVersion, encodedKey): PublishTicket`; `enqueueAll(cacheName, effectiveSchemaVersion): PublishTicket`; `enqueueHeartbeat(): PublishTicket`; `lastAssignedSequence(): Long`; `overflowCount(): Long`: contador de desbordamientos de la cola de publicación (`invalidationPublishOverflows`); cuenta **episodios** (un vaciado de la cola por desbordamiento = +1), no solicitudes descartadas; AT-D10 exige 1 tras una ráfaga de 10.000 solicitudes con capacidad 2 (PLAN-DEFECT-020); `PublishTicket`: `suspend fun awaitUpTo(timeout): PublishResult` (`Confirmed` \| `NotConfirmed`; `suspend` por PLAN-DEFECT-025) | T-4.4 |
| `HeartbeatEmitter` | core · internal | clase | constructor `HeartbeatEmitter(scope: CoroutineScope, publisher: InvalidationPublisher, randomSource: RandomSource, heartbeatInterval: Duration = DEFAULT_HEARTBEAT_INTERVAL)` (PLAN-DEFECT-017); `start()`; `close()` | T-4.5 |
| `InvalidationCoordinator` | core · internal | clase | constructor `InvalidationCoordinator(scope: CoroutineScope, originId: UUID, bus: InvalidationBus, wallClock: WallClock, monotonicClock: MonotonicClock, tracker: InvalidationTracker, publisher: InvalidationPublisher, localCaches: Map<String, LocalCache>, gapEpisodesBeforeDegrading: Int = DEFAULT_GAP_EPISODES_BEFORE_DEGRADING, gapWindow: Duration = DEFAULT_GAP_WINDOW, heartbeatInterval: Duration = DEFAULT_HEARTBEAT_INTERVAL, heartbeatTimeout: Duration = DEFAULT_HEARTBEAT_TIMEOUT, failOnBusUnavailable: Boolean = false, startTimeout: Duration = DEFAULT_START_TIMEOUT, eventSink: CacheEventSink = CacheEventSink {}, logger: SmartCacheLogger = SmartCacheLogger.NOOP)` (PLAN-DEFECT-017, PLAN-DEFECT-020, PLAN-DEFECT-022); `health: ManagerHealth` (lectura); `isChannelDegraded: Boolean` y `degradedReason: DegradedReason?` (lectura, PLAN-DEFECT-022); `stats: CoordinatorStats` (`sequenceGaps`, `gapEpisodes`, `silenceDetections`, `degradedTransitions`, `messagesIgnored`, `messagesIgnoredByReason`; PLAN-DEFECT-022); `suspend fun start()`; `onBusMessage(bytes: ByteArray)`; `close()` | T-4.6a (actor y huecos), T-4.6b (salud) |
| `LocalCache` | core · internal | interfaz | `getIfPresent(key: String): L1Entry?`; `put(key: String, entry: L1Entry, ttl: Duration)`; `invalidate(key)`; `invalidateAll()`; `cleanUp()`; `estimatedSize(): Long` (`@InternalSmartCacheApi`, PLAN-DEFECT-016) | T-2.2 |
| `SingleFlight<V>` | core · internal | clase | constructor `SingleFlight<V>(scope: CoroutineScope)` (`SupervisorJob` y dispatcher vienen del scope; PLAN-DEFECT-013); `suspend fun join(encodedKey: String, block: suspend () -> V): V` | T-2.3 |
| `L2Gateway`, `L2CircuitBreaker` | core · internal | clases | `suspend fun <T> call(operation: L2Operation, timeout: Duration, block: suspend () -> T): T` (su `finally` invoca `onAbandoned()` si la operación era la sonda y fue cancelada); `L2CircuitBreaker.tryAcquire(): Boolean`, `onSuccess()`, `onFailure()`, `onAbandoned()`, `isOpen: Boolean` | T-5.2a (pasarela), T-5.9 (cortacircuitos) |
| `InMemoryL2Store` | testkit | clase | `class InMemoryL2Store(clock: WallClock)`; el testkit define `object SystemWallClock : WallClock` (`@InternalSmartCacheApi`, opt-in) | T-3.2 |
| `InMemoryBusHub` | testkit | clase | `class InMemoryBusHub { fun newBus(): InvalidationBus }` | T-3.2 |
| `VirtualClock` | core · testFixtures | clase | `class VirtualClock(epochMillis: Long = 1_700_000_000_000L) : MonotonicClock, WallClock`; `advance(duration: Duration)` (PLAN-DEFECT-017) | T-R.2b |
| `FaultyL2Store`, `FaultyBus`, `FaultRule` | testkit | clases y sealed | `FaultyL2Store(delegate: L2Store)`; `FaultyBus(delegate: InvalidationBus)`; `addRule(rule: FaultRule)`; `FaultRule` = `Delay`, `Fail`, `DropNth`, `Duplicate`, `Reorder`, `Pause(operation: L2Operation? = null, key: String? = null)`, `Resume`, `CutSubscription`, `RestoreSubscription`, `InjectPayload(bytes: ByteArray)`, `ReturnNotApplied` (`set` con `IF_ABSENT` devuelve `false` sin escribir), `Hook(operation: L2Operation? = null, action: suspend () -> Unit)` (PLAN-DEFECT-033, punto 1, opción B). Resultados esperados por regla: PLAN-DEFECT-004, con dos ampliaciones: (a) `Fail(message)` aplica a toda operación de `L2Store` (`get`, `set`, `delete`, `deleteByPrefix`), que lanza `IOException(message)` sin efecto (PLAN-DEFECT-029; **modifica PLAN-DEFECT-004**, que solo lo fijaba para `set`); (b) en `FaultyL2Store`, `Pause` suspende como corrutina, hasta `Resume`, las operaciones que coinciden con sus filtros; con `get`, la suspensión ocurre **después** de aplicar la operación y el resultado queda retenido hasta `Resume` (PLAN-DEFECT-035, punto 2, opción A; para `set`, `delete` y `deleteByPrefix` no hay decisión); y `Hook` se ejecuta antes de aplicar la operación que coincide con su filtro (PLAN-DEFECT-032). `Hook` suspende: su acción es `suspend` (PLAN-DEFECT-033, punto 1, opción B), así que puede publicar una invalidación desde el gancho. Los filtros solo aplican en `FaultyL2Store`. La degradación de INV-I4b usa solo `DropNth` sobre el bus (PLAN-DEFECT-032, opción E), sin símbolos nuevos | T-3.3 |
| `ValkeyCommands`, `ScanCursor`, `ScanPage` | valkey · internal | interfaz y clases | §5.6 | T-6.1 |
| `ValkeyClientFactory`, `ValkeyClientSettings` | valkey · internal | interfaz y data class | `fun createCommandClient(settings: ValkeyClientSettings): ValkeyCommands`; `fun createSubscriberClient(settings: ValkeyClientSettings): ValkeyCommands`; `ValkeyClientSettings(mode, addresses, tls: Boolean, username: String?, password: CharArray?, requestTimeout: Duration?)` (`toString()` sin contraseña) | T-6.1 |
| `FakeValkeyCommands` | valkey · test | clase | implementa `ValkeyCommands` con mapa y cola en memoria (no emula el protocolo); `scanPage` pagina de `count` en `count` | T-6.1 |
| `ValkeyConnection`, `ValkeyConnection.Builder`, `ValkeyMode`, `HostAndPort` | valkey · api | clase, builder, enum, data class | §5.6 | T-6.4 |
| `L2StoreContract`, `BusContract` | core · testFixtures | clases abstractas | casos CT-L2-01…07 y CT-BUS-01…05 (ACCEPTANCE §10) | T-3.2 |
| `smartCacheManager(l2Store, bus, keyPrefix, configure)` (PUBSUB), `smartCacheManager(connection, keyPrefix, configure)` (valkey), `ManagerConfigBuilder`, `PubSubManagerConfig.Builder`, `TtlOnlyManagerConfig.Builder` | core · api; valkey · api | funciones y builders | §5.2, §5.6 (tablas de `ManagerConfig`) | T-5.1 (fábricas y setters comunes); T-4.4 (`publishTimeout`); T-4.5 (`heartbeat`); T-4.6a (`gaps`); T-4.6b (`startTimeout`, `failOnBusUnavailable`); T-5.2a (`l2RequestTimeout`, `invalidateAllTimeout`); T-5.9 (`circuit`); T-6.4 (`connection`) |
| `ttlOnlyCacheManager(l2Store, keyPrefix, configure)` | core · internal | función | §5.2, §6.7.4 | T-5.8 |
| `CacheConfig.validate(registeredCompressors: Set<Int>)` (wireIds registrados; §11, T-2.6) | core · api | función miembro | §5.5 (b) y (c), AT-PR02 (PLAN-DEFECT-005) | T-2.6 |
| `CacheConfig.Builder<K, V>.build(): CacheConfig<K, V>` y propiedades de solo lectura `l1Ttl`, `l2Ttl`, `profile`, `compressor`, `minCompressionSizeBytes`, `negativeCacheTtl`, `maxValueBytes`, `loadTimeout`, `l1Limit` (`L1Limit`, exclusivo: `Entries` o `Weight`), `weigher` | core · api | función y propiedades | §5.6 (PLAN-DEFECT-005: lectura de la configuración resuelta) | T-2.6 |
| `ByteArrayCodec`, `StringCodec(charset: java.nio.charset.Charset = UTF-8)`, `KeyCodecs` (`string()`, `long()`, `uuid()`, con `@JvmStatic`), `TypeRef<T>.type` | core · api | clases y objetos | §5.2, §5.4 (PLAN-DEFECT-006) | T-2.4 |
| `CaffeineLocalCache(clock: MonotonicClock, limit: L1Limit)`, implementa `LocalCache`; `L1Limit` (sellado, `@InternalSmartCacheApi`): `Entries(maximum: Long)` o `Weight(maximum: Long)` | core · internal | clase e interfaz sellada | §6.3 (PLAN-DEFECT-008; reloj inyectable = `MonotonicClock`); §5.6 (exclusión mutua) | T-2.2 |
| `checkExceptionMessage(message: String)`, llamada desde `SmartCacheException` | core · internal | función | AT-MSG01 (PLAN-DEFECT-007) | T-2.1 |
| `CacheConfig`, `CacheConfig.Builder<K, V>`, `CacheConfig.builder()` (campos de §5.6) | core · api | clase y builder | §5.2, §5.5, §5.6 | T-2.6 (perfil, `l1Ttl`, `l2Ttl`, `loadTimeout`, `maxValueBytes`, `minCompressionSizeBytes`); T-2.2 (`maximumEntries`, `maximumWeight`); T-2.7 (`compressor`); T-5.2a (`readFailurePolicy`); T-5.3 (`writeFailurePolicy`); T-5.4 (`schemaVersion`); T-2.6 (`negativeCacheTtl`, setter; el comportamiento es T-5.7b); T-2.5 (`builder()` de la fachada Java) |

### 11.3 Anexo B — variables y funciones del pseudocódigo (§6.3)
Cada identificador usado en §6.3 tiene tipo y valor inicial aquí. Si falta alguno, es un defecto del plan.

| Identificador | Tipo | Valor inicial o origen | Excepción o caso límite |
|---|---|---|---|
| `effectiveSchemaVersion` | `String` | `schemaVersion + "~f" + valueCodec.formatId + "c" + (compressor?.wireId ?: 0)` (D-34) | — |
| `l2Key` | `String` | `keyPrefix:cacheName:effectiveSchemaVersion:encodedKey` (§7.1) | — |
| `cachePrefix` | `String` | `keyPrefix:cacheName:effectiveSchemaVersion:` (termina en `:`) | AD-04: `users` no borra `users2` |
| `effectiveTtl` | `Duration` | `ttl ?: l2Ttl` en `put` | `ttl ≤ 0` o `ttl > l2Ttl` ⇒ `IllegalArgumentException` |
| `effectiveL2Ttl` | `Duration` | `l2Ttl × (1 + randomSource.nextSymmetric(l2TtlJitterRatio))` en la carga | — |
| `ticket` | `Ticket` | `issueTicket(...)` antes de leer L2 | — |
| `readResult` | `EnvelopeReadResult` | `Valid`, `Negative`, `Absent`, `Expired`, `Corrupt`, `Unsupported` | `FAIL_CLOSED` en error de L2 ⇒ `L2UnavailableException` |
| `outcome` | `DecodeOutcome` | `decodeOutcome(readResult)`: `Value(valueCodec.decode(payload))`; si el códec lanza ⇒ `Corrupt(DECODE)`; sobre con compresor no registrado ⇒ `Unsupported(COMPRESSION_UNAVAILABLE)` | `Corrupt`/`Unsupported` emiten `CodecError(reason)`; solo `Corrupt` se repara con `ALWAYS` |
| `decodedValue` | `V` | `outcome.value` cuando `outcome is Value` | — |
| `encodedPayload` | `ByteArray` | `valueCodec.encode(loadedValue)`, una sola vez | `CodecException` ⇒ `CodecError`; `size > maxValueBytes` ⇒ `ValueRejected` |
| `writeResult` | `WriteResult` | `APPLIED` \| `NOT_APPLIED` \| `FAILED` (retorno de `writeL2`) | `NOT_APPLIED` ⇒ `PopulateSkipped(NOT_APPLIED)` |
| `weight` | `Int` | `weigher?.weigh(key, value) ?: 1`; ausencias: `ABSENT_ENTRY_WEIGHT` | `< 0` o excepción ⇒ `PopulateSkipped(INVALID_WEIGHT)` |
| `publishResult` | `PublishResult` | `Confirmed` \| `NotConfirmed` | `NotConfirmed` no falla la operación |
| `knownOrigins` | `Map<UUID, OriginState(lastSequence: Long, lastSeenAt: Long)>` | vacío al arrancar; se limpia en `onRecovered` | purga por `ORIGIN_RETENTION_FACTOR` |
| `lastOwnSequenceSeen` | `Long?` | `null` al arrancar | — |
| `lastOwnMessageSeenAt` | `Long` (nanos monotónicos) | instante de `start()` | — |
| `currentEpisodeStartedAt` | `Long?` (nanos monotónicos) | `null`; se limpia en `onRecovered` | — |
| `recentGapEpisodes` | `ArrayDeque<Long>` (nanos monotónicos) | vacío; se limpia en `onRecovered` | se descartan los anteriores a `gapWindow` |
| `gapEpisodeWindow` | `Duration` | `heartbeatInterval × (1 + HEARTBEAT_JITTER_RATIO)` | — |
| `degradedReason` | `DegradedReason?` | `null` si `Healthy` | `STARTUP_UNCONFIRMED`, `SILENCE`, `GAP_STORM`, `COORDINATOR_OVERFLOW` |
| `ownOriginId` | `UUID` | aleatorio, uno por manager, al construirlo | — |
| `consecutiveOwnHeartbeats` | `Int` | `0`; se reinicia con `onRecovered` y con un hueco propio o línea base (§6.3) | — |
| `isBaseline` | `Boolean` | `lastOwnSequenceSeen == null` (primer mensaje propio tras arranque o tras un hueco propio) | no cuenta para recuperación (AT-D07) |
| `isChannelDegraded` | `Boolean` | `false`; `@Volatile`; se fija antes de `markAllInvalidated` | — |
| `coordinatorOverflow` | `AtomicBoolean` | `false`; lo activa el `BusListener` si `trySend` falla | el actor lo consume antes del siguiente mensaje |
| `silenceMillis` | `Long` | `(monotonicClock.nowNanos() - lastOwnMessageSeenAt) / 1_000_000` en el momento de detección | se emite en `ChannelSilenceDetected` |
| `inFlightLoads` | `ConcurrentHashMap<String, Deferred<V>>` | vacío | ver §6.3 (single-flight) |
| `cacheScope` | `CoroutineScope` | `CoroutineScope(SupervisorJob() + dispatcher)`; `dispatcher` = `Dispatchers.Default` salvo inyección | cancelado en `close()` |
| `localCache` | `LocalCache` | una por caché registrada | — |
| `tracker` | `InvalidationTracker` | uno por manager | — |
| `l2Gateway` | `L2Gateway` | uno por manager | — |
| `invalidationPublisher` | `InvalidationPublisher` (o `NoOpInvalidationPublisher` en `TTL_ONLY`) | uno por manager | — |
| `weigher` | `Weigher<K, V>?` | `null` si no hay `maximumWeight` | ver `INVALID_WEIGHT_SENTINEL` |
| `registeredCompressorOrNull` | `Compressor?` | `compressor` de la caché, si está registrado | — |
| `minCompressionSizeBytes` | `Int` | de la configuración de la caché (§5.6) | — |
| `randomSource`, `wallClock`, `monotonicClock` | `RandomSource`, `WallClock`, `MonotonicClock` | inyectados (§9.4) | — |
| `stats` | `CacheStats` / `ManagerStats` | contadores `LongAdder` (§5.6) | — |
| `utf8Size(s)` | función | bytes UTF-8 de `s` | `> MAX_KEY_BYTES` ⇒ `IllegalArgumentException` |
| `onGapDetected`, `onLossDetected`, `registerOwnHeartbeat`, `onRecovered` | funciones del coordinador | §6.3 | — |
| `evictLocally`, `populateIfStillValid`, `populateAbsenceIfStillValid`, `cacheAbsenceIfEnabled` | funciones de la ruta de lectura y escritura | §6.3, §6.7.1 | — |
| `effectiveSchemaVersionOf(cacheName)`, `localCacheOf(cacheName)`, `registeredCaches`, `flushAllLocalCaches()` | funciones y conjunto | del manager (§5.6) | `cacheName` no registrado ⇒ `MessageIgnored(UNKNOWN_CACHE)` |

### 11.4 Anexo C — ci.yml mínimo (T-0.1)
El archivo exacto que se crea en T-0.1. Es un marcador: el build real entra en T-0.9. Las acciones se fijan por SHA en T-0.9 **[VERIFICAR]** el SHA vigente.

```yaml
name: ci
on:
  pull_request:
permissions:
  contents: read
jobs:
  ci:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4   # se fija por SHA en T-0.9
        with:
          persist-credentials: false
      - run: 'echo "T-0.1 placeholder: el job ci existe y es requerido; el build real entra en T-0.9"'
```

**`.gitignore` mínimo (T-0.1)**, lo que T-0.1 cita como «lista en Anexo C»:

```
.gradle/
build/
!gradle/wrapper/gradle-wrapper.jar
.idea/
*.iml
.vscode/
.DS_Store
*.class
*.log
.env
.env.*
local.properties
spikes/build/
```

## 12. Normas open source y publicación (resumen; ejecución en T-0.1…T-0.3, T-10, T-11)
`LICENSE` + `NOTICE` con SPDX (`SPDX-License-Identifier: Apache-2.0` en cada archivo fuente) · README con comparación y limitaciones · `CONTRIBUTING.md` con DCO · `CODE_OF_CONDUCT.md` · `SECURITY.md` · `MAINTAINERS.md` · plantillas de issues y PR · `CODEOWNERS` · `CHANGELOG.md` (Keep a Changelog) con SemVer · CI (compilación, pruebas, lint, cobertura, análisis de dependencias) · Dependabot · Maven Central con firma GPG. **Uso de "Valkey"**: descripción nominativa ("compatible with Valkey"), sin sugerir afiliación; aviso: *"Valkey is a trademark of LF Projects, LLC. smart-cache is an independent project and is not affiliated with or endorsed by the Valkey project or LF Projects."* Idioma por archivo: **inglés** para consumo y contribución (README, CONTRIBUTING, SECURITY, CODE_OF_CONDUCT, MAINTAINERS, CHANGELOG, NOTICE, plantillas de issues y PR, `docs/*.md`) y para KDoc/Javadoc; **español** para PLAN, RISKS y `docs/plan/*`; **español** para los ADR (`docs/adr/*`; D-18 cerrada: los ADR siguen el idioma del plan). Los mensajes de excepción van en inglés con formato `<campo> <regla>` (p. ej. `l1Ttl must be > 0`). Los comentarios de los snippets de §5 no son normativos.

**Contenido mínimo de `SECURITY.md`** (en inglés; lo verifica AT-OS12): (1) versiones soportadas (la última menor publicada; antes de 1.0, solo la última versión); (2) canal privado: *Private vulnerability reporting* de GitHub, y ningún otro; (3) plazos: acuse de recibo en ≤ 7 días naturales y evaluación inicial en ≤ 14; (4) divulgación coordinada: aviso GHSA con CVE solicitado por GitHub, embargo hasta que haya versión corregida o 90 días, lo que ocurra antes; (5) huella de la clave PGP con la que se firman los artefactos y cómo verificar firmas y la atestación de procedencia (`gh attestation verify`); (6) alcance: el modelo de amenazas de §7.4 (lo que no está protegido no es una vulnerabilidad de la librería, p. ej. un servicio autorizado que escribe en L2); (7) que el código del mantenedor no tiene revisión externa (DM-1, R-8).
**Contenido mínimo de `MAINTAINERS.md`**: mantenedor y forma de contacto público; política de revisión (DM-1); **procedimiento de emergencia si el check `DCO` no responde** (DM-12): el mantenedor verifica a mano que cada commit del PR tiene `Signed-off-by`, desactiva temporalmente el check requerido en el ruleset, fusiona, lo reactiva en el mismo día y lo registra en un ADR con fecha y número de PR; procedimiento de *release* de emergencia (T-11.1 sin el ensayo `rc`).

---

## 13. ADR

### 13.1 Lista (estado inicial **Propuesto**) y tarea responsable
| ADR | Tema | Tarea responsable |
|---|---|---|
| ADR-000 | Nombre del proyecto y colisiones conocidas | T-0.3 |
| ADR-001 | API real de Glide (bytes, SET NX PX, UNLINK, PUBLISH, SCAN) | S-1 |
| ADR-002 | Pub/sub de Glide: pérdida, re-suscripción, versión mínima, ACL | S-2 |
| ADR-003 | Catálogo y nombres de métricas de §8.2 (normativos) y `load.duration` | T-9.1 |
| ADR-003b | Latencias de referencia de Glide | S-3 |
| ADR-004 | Java mínimo por módulo, JUnit 5 vs 6 y matriz de CI | T-0.4 |
| ADR-005 | mockk sobre Glide e interfaz `ValkeyCommands` | S-4 |
| ADR-006 | DCO2 (beta) frente a `dcoapp/app`; correos `noreply` | T-0.2 |
| ADR-007 | Modularidad M-1…M-7 y comprobaciones de build (incluye lista de transitivas) | T-0.8a |
| ADR-008 | Protección de rama con mantenedor único (DM-1) | T-0.2 |
| ADR-009 | Aprobación de `kotlinx-coroutines-test` (DM-2) | T-0.4 |
| ADR-010 | Herramientas de build decididas en DM-3 y DM-42 (Spotless/ktlint, ABI y CycloneDX sí; Dokka, plugin de publicación y JMH no) | T-0.4 |
| ADR-011 | No usar *keyspace notifications* | T-4.6a |
| ADR-012 | `schemaVersion` en la clave e invalidación entre versiones | T-5.4 |
| ADR-013 | Observation API en Micrometer: **diferido a 0.2.0** (DM-40); no se escribe en 0.1.0 | — |
| ADR-014 | Uso nominativo de "Valkey" en artefactos | T-0.3 |
| ADR-015 | Rangos mínimos de Jackson 2, Jackson 3 y OpenTelemetry | T-8.1 |
| ADR-016 | Evidencia de la verificación manual contra Valkey real: TLS, rotación y *failover* | T-6.5 |
| ADR-017 | Reacción ante un hueco aislado y episodios de hueco (DM-15, D-19) | T-4.6a |
| ADR-018 | Procedimiento de publicación: verificación de la atestación, firma GPG local, custodia de la clave y subida al Central Portal (D-41) | T-11.1 |
| ADR-019 | Formatos JSON y Protobuf con kotlinx.serialization 1.11.0; envelope JSON; tipos soportados (DM-21, DM-27, DM-29) | T-8.4 |
| ADR-020 | Compresión: LZ4 (V-23), Zstd diferido (DM-40, V-21), descarte de aircompressor (V-24), envelope, umbral de ganancia, WARN sin JNI; resultados de S-5 y S-6 | T-8.5 |
| ADR-021 | Perfiles: valores iniciales y regla de calibración (§6.7.3) | T-9.5 |
| ADR-022 | Caché de ausencias: TTL, carrera y límites (§6.7.1) | T-5.7b |
| ADR-023 | Modo `TTL_ONLY` (DM-25, §6.7.4) | T-5.8 |
| ADR-024 | Métricas de codec y compresión (DM-26; nombres en ADR-003) | T-9.1 |
| ADR-025 | Cortacircuitos de L2 (DM-39, §6.8) | T-5.9 |
| ADR-026 | Recorte de 0.1.0 (DM-40), job `contract-valkey` y job `compression-musl` (DM-41) | T-6.6 |
| ADR-027 | Verificación de dependencias de Gradle (SHA-256 y PGP) | T-0.5 |
| ADR-028 | SBOM CycloneDX y atestación de procedencia en `release.yml` (DM-42) | T-11.2 |
| ADR-030 | API pública de configuración: `keyPrefix` posicional, builders PUBSUB/TTL_ONLY, `CharArray` y `refreshClientPassword` (§13.3) | T-R.1 |
| ADR-029 | Conexión segura por defecto: *builder* con TLS y credenciales (DM-20) | T-6.4 |
| ADR-031 | Excepción temporal a G0 mientras el repositorio es privado (T-0.3 a T-0.9 sin T-0.2 cerrada) | T-0.2 |

### 13.2 Plantilla (`docs/adr/NNN-titulo.md`)
```
# ADR-NNN: <título>
Estado: Propuesto | Aceptado | Sustituido por ADR-MMM
Fecha: AAAA-MM-DD
## Contexto / pregunta
## Alternativas evaluadas (≥ 2) y criterios
## Método (comando exacto y entorno: SO, JDK, versión de Glide y de Valkey; sin hostnames, rutas ni datos personales)
## Resultado (datos medidos, no opiniones)
## Decisión y consecuencias (secciones de PLAN.md afectadas)
```

---

### 13.3 ADR-030 — API pública de configuración y de conexión (aceptado; texto normativo)
Estado: Aceptado · Fecha: 2026-12-10 · Responsable: T-R.1 (la API se congela en el volcado ABI de T-R.1; cambiarla después exige ADR nuevo).
**Contexto.** La revisión del 2026-12-10 encontró: `keyPrefix` obligatorio validado en ejecución (D-39); builders de PUBSUB y TTL_ONLY compartidos, con campos prohibidos que solo fallan en ejecución; contraseñas como `String` inmutables; y `rotatePassword`, nombre que sugiere un cambio en el servidor cuando solo cambia el cliente.
**Decisión.**
1. **`keyPrefix` posicional.** Las fábricas reciben `keyPrefix: String` como parámetro obligatorio: `smartCacheManager(l2Store, bus, keyPrefix, configure)`, `ttlOnlyCacheManager(l2Store, keyPrefix, configure)` (interna, DM-44) y `smartCacheManager(settings, keyPrefix)` (DM-44). Java: `SmartCacheManagers.builder(l2, bus, keyPrefix)` y `ttlOnlyBuilder(l2, keyPrefix)`. No hay valor por defecto (D-39). El formato (`[A-Za-z0-9_.-]{1,32}`) se valida al construir (AT-C01).
2. **Builders separados.** `ManagerConfig.Builder` es la clase base abstracta con los setters comunes (`instanceLabel`, `l2RequestTimeout`, `invalidateAllTimeout`, `circuit`, `compressor`, `addListener`, `onClose`). `PubSubManagerConfig.Builder` añade los setters de canal. `TtlOnlyManagerConfig.Builder` no los tiene: usarlos es error de compilación (AT-T03).
3. **Setters de grupo para campos acoplados, sin tipos nuevos.** `heartbeat(interval, timeout)`, `gaps(episodesBeforeDegrading, window)` y `circuit(failuresToOpen, initial, max)` reemplazan sus campos a la vez. No se introducen value classes ni tipos envoltorio. `l1Ttl` y `l2Ttl` siguen siendo setters separados, validados en `cache(...)`.
4. **Contraseñas como `CharArray`.** `ValkeyConnection.Builder.credentials(username: String, password: CharArray)` y `refreshClientPassword(newPassword: CharArray)`. El puerto interno `ValkeyCommands.updatePassword(CharArray)` ya usa este tipo. **Copia defensiva:** la librería copia el array al recibirlo y nunca modifica ni borra el array del llamador; borra solo su copia tras entregarla a GLIDE. Si GLIDE exige `String`, la conversión queda dentro de `GlideStandaloneCommands`/`GlideClusterCommands`: la API pública no cambia, y la copia `String` que GLIDE retenga no se puede borrar (se documenta en el KDoc y en `operations.md`). La forma exacta de GLIDE se mide en S-1 (b1). Snippet de §5.5: `System.getenv(...).toCharArray()`, dentro de `HAPPY_PATH_MAX_LINES_PRODUCTION`.
5. **`refreshClientPassword` (renombrado de `rotatePassword`).** Cambia solo la contraseña de los clientes de la conexión; no cambia la ACL del servidor, que el operador modifica aparte (`ACL SETUSER`). **Orden:** primero el cliente suscriptor, después el cliente de comandos. **Sin rollback automático** (un rollback también puede fallar). **Fallo parcial:** si el segundo cliente falla, la conexión entra en el estado `PASSWORD_PENDING`, lanza `L2UnavailableException` con mensaje fijo, y las operaciones siguen la política de §6.4 hasta que una `refreshClientPassword` correcta devuelva la conexión a `READY`. **Requisito operativo:** durante la transición el servidor debe aceptar ambas contraseñas (`>old` y `>new` en la ACL); esto se verifica en S-1 (b2) y (b3). Este orden cierra la contradicción entre §15 y AD-19d.
6. **`fromClients` y loopback.** `fromClients` no verifica TLS (los clientes son opacos): la responsabilidad se documenta en KDoc y en `operations.md`, sin WARN por llamada. `insecureForLocalDevelopment()` no bloquea hosts no loopback (Docker Compose y Testcontainers los usan); el WARN indica el host si no es loopback.
**Consecuencias.** Cambian §5.2, §5.3, §5.5, §5.6 y DM-20; AT-C01 (solo formato de `keyPrefix`), AT-T01, AT-T03 (compilación negativa), AT-J05, AD-19 y AD-19d; el reparto de T-R.1 cambia con el Anexo A. No cambia el protocolo ni el formato de L2.
**Alternativas descartadas.** (a) Value classes para TTL, heartbeat, circuito y L1: aumentan líneas en los snippets y no evitan los fallos de orden entre campos, que se resuelven con setters de grupo. (b) `keyPrefix` con valor por defecto `sc`: viola D-39 y R-55. (c) Crear un cliente nuevo y cerrar el anterior para rotar: contradice AD-19d y V-31 (rotación en caliente).

---
## 14. Decisiones que requieren al mantenedor

| ID | Decisión | Resolución | Alternativas descartadas |
|---|---|---|---|
| DM-2 **DECIDIDA** | ¿`kotlinx-coroutines-test`? | **Aprobado** por el mantenedor (2026-11-23); se registra en ADR-009 (T-0.4). | Se descartó el puerto `Scheduler` propio (D-25). |
| DM-1 **REVISADA** (decisión del mantenedor, opción D) | Protección de `main` con PR obligatorio y 0 aprobaciones para todos. | **Opción D completa**: sin aprobación, sin bypass y sin segunda cuenta; el mantenedor fusiona sus PR tras `ci` y `DCO`. La prueba de comportamiento de T-0.2 es la (1): el mantenedor fusiona sin bypass. Con esta opción "administradores incluidos" se cumple. Se descarta verificar PR externos con una segunda cuenta. ADR-008. | (a) Segunda persona con escritura y revisión obligatoria: única garantía de revisión independiente, pero depende de alguien. (b) Bypass solo para PR: requiere confirmar que no omite `ci` ni `DCO`. |
| DM-3 **DECIDIDA** | Herramientas de build. | **Adoptadas:** Spotless+ktlint y validación ABI integrada de Kotlin (y, por DM-42, el plugin CycloneDX). **No adoptadas:** Dokka (documentación con `javadoc`), plugin `com.vanniktech.maven.publish` (publicación con `maven-publish` + `signing`; T-11.1 pasa a L) y JMH. Decisión del mantenedor. | Adoptar Dokka, el plugin de publicación o JMH: más automatización; ver ADR-010. |
| DM-4 **DECIDIDA** | JUnit Jupiter 5.14.x frente a 6.1.x. | **5.14.x**, decidido por el mantenedor; matriz JDK 11/17/21 (jackson3 solo 17/21). | 6.1.x exige Java 17 para ejecutar pruebas y dejaría JDK 11 sin cobertura de ejecución. |
| DM-5 **DECIDIDA** | Bytecode de jackson2 (y de gson cuando llegue en 0.2.0). | **Java 11**, decidido por el mantenedor: misma cadena de toolchain y CI que el núcleo. | Java 8 en esos dos módulos: más alcance, pero una matriz extra y pruebas en un JDK que no está en la CI. |
| DM-6 **DECIDIDA** | `load.duration` en OpenTelemetry, donde los instrumentos son observables y no admiten histograma. | **Dos contadores observables**: `smartcache.load.duration.sum` y `smartcache.load.duration.count` (decidido por el mantenedor). Micrometer sí usa `Timer`. Nombres exactos de la API a confirmar en T-9.2. | `DoubleHistogram` síncrono alimentado por `CacheListener`: da percentiles, pero rompe la regla de instrumentos solo observables en OTel. |
| DM-7 **DECIDIDA (aplica en 0.2.0)** | Uso de la Observation API de Micrometer. | **Solo en L2 y *loader***; los contadores de L1 salen de `CacheStats` (`FunctionCounter`/`FunctionTimer`), sin asignar objetos en el *hit* de L1. El módulo Micrometer se difiere a 0.2.0 (DM-40); esta decisión se aplicará entonces. | Observaciones en todo el ciclo: más uniforme, pero el *hit* de L1 asigna objetos y encarece la ruta caliente. |
| DM-8 **DECIDIDA** | Mapper por defecto de Jackson en Kotlin. | **Registrar `jackson-module-kotlin` si está en el classpath**, por comprobación reflectiva de la clase; sin dependencia dura. | Sin él, los `data class` no deserializan. Alternativa descartada: que el consumidor lo registre siempre. |
| DM-9 **DECIDIDA** | ¿Publicar `smart-cache-testkit`? | **Sí**, marcado experimental y dentro del BOM; no cuenta para cobertura (decidido por el mantenedor). | Sin publicar: menos superficie y mantenimiento, pero los consumidores escriben sus propios dobles. |
| DM-10 **DECIDIDA** | Marca "Valkey" en el nombre del artefacto `smart-cache-valkey`. | **Mantener el nombre**, con descripción nominativa y aviso de marca de LF Projects; la política de uso se confirma en T-0.3 y ADR-014 **[VERIFICAR]** (decidido por el mantenedor). | Renombrar a `smart-cache-glide` (también es marca de terceros) o `smart-cache-l2` (genérico; el backend no se ve de un vistazo). |
| DM-11 **DECIDIDA** | Valores por defecto de §6.6. | **Aprobados tal como están** (decidido por el mantenedor). Se revisan al cierre de la Fase 1 con los datos de S-2 y S-3; cualquier cambio requiere ADR. | Ajustarlos ahora sin datos. |
| DM-12 **DECIDIDA** | DCO2 está en beta. | **DCO2 como check requerido, con plan B a `dcoapp/app`**: si en T-0.2 su comportamiento con correos `noreply` no está claro, se cambia (ADR-006; decidido por el mantenedor). Si DCO2 deja de responder, rige el procedimiento de emergencia de `MAINTAINERS.md` (§12). | `dcoapp/app` directamente: referencia con más historial, pero sin la línea de reemplazo que el proyecto ya usa. |
| DM-13 **DECIDIDA** | Rangos mínimos de terceros. | **Jackson 2 ≥ 2.21 (LTS), Jackson 3 ≥ 3.1 (LTS), OpenTelemetry API ≥ 1.40**; se confirman en ADR-015 antes de T-8.1 **[VERIFICAR]** (decidido por el mantenedor). Gson y Micrometer se difieren a 0.2.0 (DM-40). | Solo la última versión estable: menos pruebas, pero excluye a consumidores con versiones anteriores. |
| DM-14 **DECIDIDA** | Coste cuadrático del *heartbeat*. | **5 s por defecto**, configurable (decidido por el mantenedor). Con la configuración por defecto, la detección de silencio ronda los 15 s. Aceptable hasta cientos de instancias; por encima, subir `heartbeatInterval`. | 10 s: mitad de tráfico, pero detección de silencio de unos 30 s. |
| DM-15 **DECIDIDA** | Ante un hueco aislado de secuencia. | **Híbrido configurable** (decidido por el mantenedor): hueco ⇒ vaciar L1 y anular *tickets*; `DEGRADED` por silencio o por `gapEpisodesBeforeDegrading` (3) **episodios** de hueco en `gapWindow` (60 s). Precisión del 2026-12-10 (revisión): se cuentan episodios, no huecos por origen, porque un solo corte del suscriptor produce un hueco por cada origen activo (D-19). S-2 mide si hay huecos **sin** reconexión; si los hay, subir el rigor bajando `gapEpisodesBeforeDegrading` (1 = degradar ante el primer episodio). | Alternativas: degradar siempre (más cautela, apaga L1 en toda la flota) y solo vaciar (sin red de seguridad). ADR-017. |
| DM-16 **DECIDIDA** | M-4 frente a los módulos adaptadores. | **Se permite el tipo de su propia librería, con lista cerrada** (`M4_ALLOWED_EXTERNAL_TYPES_BY_MODULE`, §4.2), decidido por el mantenedor. | Prohibirlo sin excepciones: el consumidor no podría personalizar el mapper (`Instant`/`LocalDate` fallarían sin `JavaTimeModule`) y OTel/Micrometer solo funcionarían con instancias globales. ADR-007. |
| DM-17 **DECIDIDA** | Idioma de los documentos de consumo. | **Inglés** (README, CONTRIBUTING, SECURITY, `docs/*.md`), decidido por el mantenedor. | Español: menor alcance de la comunidad. |
| DM-18 **DECIDIDA** | `invalidateAll`: `SCAN` frente a contador de generación. | **`SCAN` + `UNLINK`** sobre el prefijo de la propia `schemaVersion` (decidido por el mantenedor): sin estado extra ni claves huérfanas; O(keyspace) y no atómico, documentado. | Contador de generación: O(1), pero cada lectura consulta el contador y quedan claves huérfanas hasta su TTL. |
| DM-19 **DECIDIDA, revisada por DM-39 y DM-40** | Propuestas de recorte de alcance de la revisión de 2026-11-23 (0.1.0 = core+valkey+un Jackson+testkit; sin OTel/Micrometer/Gson; sin `schemaVersion`/INV-I9; sin batching; sin spans; sin flags del sobre; sin ejemplos ni JMH; lápida en L2; cortacircuitos de L2). | **No se aplicaron**, salvo lo que revisan DM-39 (el cortacircuitos de L2 entra en 0.1.0) y DM-40 (Gson y Micrometer salen de 0.1.0). La lápida en L2 sigue diferida. | Reabrir solo con presión de tiempo; orden de recorte en §11.1. |
| DM-20 **DECIDIDA** (2026-12-10; forma de la API en ADR-030) | Conexión a Valkey: `standalone`/`cluster` sin TLS ni credenciales, o una API segura. | **Builder seguro**: `ValkeyConnection.builder()` con `mode`, `addresses`, `credentials` y TLS **siempre activo** salvo `insecureForLocalDevelopment()` explícito (que avisa en WARN); `refreshClientPassword`; `fromClients` para CA propia, mTLS u otras configuraciones avanzadas. Se eliminan `standalone` y `cluster` (§5.6, ADR-029). Decidido por el mantenedor. | Solo `fromClients` (API mínima, pero la experiencia y el ejemplo de producción empeoran); mantener `standalone`/`cluster` solo para desarrollo (los cuatro revisores lo marcaron inseguro por defecto). |
| DM-21 **DECIDIDA** (2026-11-28) | Formatos JSON y Protobuf en L2. | `kotlinx-serialization-json` y `-protobuf` 1.11.0 en `smart-cache-kotlinx` (`api`); JSON y Protobuf configurables; reglas de evolución de §5.4. | `protobuf-java` con codegen: exige `.proto` en cada consumidor. ProtoBuf de kotlinx es experimental (V-22): se asume y se confina a un módulo. Formatos en el núcleo: viola M-2. |
| DM-22 **DECIDIDA** (2026-11-28; alcance revisado por DM-40) | Compresión. | LZ4 `at.yawk.lz4:lz4-java:1.15.0` en `smart-cache-compression`; compresores propios con `wireId` 3..255 (§5.4). Zstd (`com.github.luben:zstd-jni:1.6.0-1`) se difiere a 0.2.0 con el `wireId` 2 reservado (DM-40). No se usa la compresión nativa de GLIDE (experimental desde 2.4.0; prohibido combinarla con la nuestra). Alpine amd64 se prueba en CI (job `compression-musl`, DM-41). | `io.airlift:aircompressor` 3.16 (Java 25, V-24). Compresión en el núcleo: viola M-2. |
| DM-24 **DECIDIDA** (2026-11-28) | Caché de ausencias. | `negativeCacheTtl` desactivada por defecto y en todos los perfiles (DM-33); límite `≤ l2Ttl`; carrera documentada (§6.7.1). | Lápida en L2 (D-17 b): cierra la carrera, pero añade un invariante y un coste de lectura; sigue diferida. |
| DM-25 **DECIDIDA** (2026-11-28) | Modo de invalidación. | `PUBSUB` por defecto; `TTL_ONLY` sin bus ni coordinador (§6.7.4); la elección la hace el archivo (DM-44). | Bus nulo dentro del modo normal: degradaría L1 (D-19). |
| DM-26 **DECIDIDA** (2026-11-28) | Métricas de codec y compresión. | Contadores acumulados en `CacheStats` (§5.6); sin eventos nuevos en la ruta de L1. | Un evento por codificación: asignaciones en L2 y ruido en la observabilidad. |
| DM-27 **DECIDIDA** (2026-11-28) | Valores que el formato no puede representar (p. ej. `null` en lista con PROTOBUF). | `put` lanza `CodecException(UNSUPPORTED_SHAPE)` sin escribir; la carga devuelve el valor sin cachear y emite `CodecError`; sin cambio automático de formato (D-32). | Cambiar de formato automáticamente; guardar un valor parcial. |
| DM-28 **DECIDIDA** (2026-11-28) | Mensajes de error de la librería. | En inglés, una línea, máximo 120 caracteres ASCII, sin claves, valores, payloads ni texto de negocio (§5.2; AT-MSG01). Los nombres de parámetro y de formato son válidos. | Mensajes en español o con contexto detallado del consumidor. |
| DM-29 **DECIDIDA** (2026-11-28) | Legibilidad de JSON en L2. | Envelope JSON `{"f","e","v"\|"a"}` cuando el formato es JSON y no hay compresión; binario en otro caso; detección por primer byte (§7.2, D-31). | JSON crudo (sin ausencias ni metadatos); binario siempre (no legible). |
| DM-30 **DECIDIDA** (2026-11-28) | Fallos de escritura con L2 caído. | `put` con `writeFailurePolicy` (`FAIL_CLOSED` por defecto, `FAIL_OPEN` opcional con evento); `invalidate` siempre lanza (§6.4). | Todo `FAIL_OPEN` con evento: un `invalidate` fallido dejaría datos viejos sin aviso. |
| DM-32 **DECIDIDA** (2026-11-28) | Polimorfismo (`sealed`) en cachés. | Permitido en JSON y PROTOBUF si cada subclase tiene `@SerialName` (nombre de serie estable; V-27). Sin él, la caché se rechaza al construirse (AT-TY05). Prioridad: simplificar al consumidor sin riesgo técnico. | Rechazarlo siempre: simple, pero obliga al consumidor a escribir envoltorios manuales. |
| DM-33 **DECIDIDA** (2026-11-28) | Guardar `null` y colecciones nulables con PROTOBUF. | Por defecto no se guarda `null`: un `null` del loader no se cachea. Guardarlo es una opción explícita (`negativeCacheTtl`, con TTL) para fuentes que consideran válido el `null`; ningún perfil la activa. Las colecciones nulables con PROTOBUF se rechazan al construir la caché: es una corrupción silenciosa verificada, no una elección sobre `null`. Los surrogates sueltos no se detectan por valor (coste O(n) en cada escritura); se documenta como límite (R-42). | Validar cadenas en cada escritura, con coste; o usar JSON para esos tipos. |
| DM-34 **DECIDIDA** (2026-11-28, revisión adversaria) | Lectura del canal Valkey. | Solo `tryGetPubSubMessage` con backoff (verificado en V-28: no bloquea); prohibido `getPubSubMessage` (deja un `Future` huérfano que consume mensajes) y prohibidas las interrupciones sobre el cliente nativo. `close()` activa una bandera de parada, espera a que el bucle termine y cierra el suscriptor (AD-18, AT-V01). | `runInterruptible` sobre `getPubSubMessage`: depende de cómo responda Glide a `Thread.interrupt` (no verificado). |
| DM-38 **DECIDIDA** (2026-11-28, verificado) | Argumentos de `publish` en GLIDE. | Se llama al cliente de GLIDE como `publish(mensaje, canal)`: la API tipada 2.6.0 recibe primero el mensaje (V-28, G4). El puerto `ValkeyCommands.publish(channel, payload)` lo adapta en `GlideValkeyCommands`; AD-06 y S-1 lo prueban con un suscriptor real. Una publicación en vuelo por publicador (V-28, G6). | Confiar en el orden del nombre del parámetro: se invierte en silencio. |
| DM-35 **DECIDIDA** (2026-11-28, revisión adversaria) | `invalidateAll` en cluster. | El cliente GLIDE de cluster reparte el `UNLINK` multi-clave por slot (verificado en V-28, G3). AD-17 repite la comprobación contra cluster real en S-1. | `UNLINK` directo al servidor sin cliente: falla con `CROSSSLOT` (verificado con `valkey-cli`). |
| DM-36 **DECIDIDA** (2026-11-28; ampliada el 2026-12-10) | Confianza en el canal pub/sub. | Sin firma en 0.1.0; ACL de Valkey por servicio obligatoria y documentada, para el canal **y** para las claves (§7.3, §7.4, T-10.2); comprobaciones de D-37 (`STALE`, `SEQUENCE_JUMP`, `DUPLICATE`, `FORGED_OWN_ORIGIN`) que hacen visible la manipulación y acotan su efecto (G5). HMAC en `docs/ideas.md` (versión de protocolo 2). | Firmar mensajes en 0.1.0: exige gestión de claves y rotación. |
| DM-37 **DECIDIDA** (2026-11-28, revisión adversaria) | Parseo de bytes de L2 no confiables. | Límite de tamaño y profundidad antes de parsear (§7.2): `MAX_JSON_DEPTH` = 64. | Confiar solo en el límite de `maxValueBytes`: insuficiente (StackOverflowError medido). |
| DM-31 **DECIDIDA** (2026-11-28) | Perfiles. | `SIMPLE_JSON` (por defecto), `BALANCED`, `HIGH_THROUGHPUT`, `LARGE_PAYLOADS` con la tabla de §5.6; el formato va en el perfil; un valor explícito gana siempre. | Mantener `DEFAULT` y `LOW_LATENCY` sin formato por perfil. |
| DM-39 **DECIDIDA** (2026-12-10) | ¿Cortacircuitos de L2 en 0.1.0? | **Sí, mínimo** (§6.8, D-35): por manager; abre tras `l2FailuresToOpen` fallos seguidos; espera con *backoff* exponencial entre `l2CircuitOpenInitial` y `l2CircuitOpenMax`; una sola sonda real en `HALF_OPEN`. Revisa DM-19. ADR-025. Decidido por el mantenedor. | No incluirlo y documentar el comportamiento ante caída total (R-25): cada petición pagaría `l2RequestTimeout` con Valkey caído. |
| DM-40 **DECIDIDA** (2026-12-10) | Alcance de 0.1.0 frente a la estimación (72 días nominales; ≈ 122 calibrados, §11.1). | **Recortar desde el arranque** `smart-cache-gson`, `smart-cache-micrometer` (métricas y spans) y el compresor Zstd; pasan a 0.2.0. `LARGE_PAYLOADS` usa LZ4. Se mantienen Jackson 2 y 3, kotlinx (JSON y Protobuf), LZ4, OpenTelemetry y testkit. Estimación recalculada en §11.1. ADR-026. Decidido por el mantenedor. | Mantener todo el alcance y reestimar (≈ 120 días con factor 1,7); recorte mayor (sin Protobuf ni compresión ni Jackson 3). |
| DM-41 **DECIDIDA** (2026-12-10) | ¿Valkey real y Alpine en CI? | **Sí**: job `contract-valkey` con el binario `valkey-server` compilado desde el tarball fuente verificado (sin Docker; standalone y cluster de 3 primarios; ACL restringida) y job `compression-musl` en contenedor `eclipse-temurin:21-alpine` (contenedor de *job* de GitHub Actions; las librerías de prueba no cambian). Son los únicos jobs de CI que usan un servicio o contenedor externo; ningún otro job ni `./gradlew build` los necesita. ADR-026. Decidido por el mantenedor. | Solo el binario de Valkey (Alpine como «no probado»); mantener todo manual. |
| DM-44 **DECIDIDA** (2026-12-15) | Configuración de infraestructura, modo de invalidación y compresores en un archivo. | La conexión a Valkey (endpoints, modo standalone o cluster, TLS, nombres de variables de credenciales), el modo de invalidación y los compresores se leen de un archivo `java.util.Properties` (`SMARTCACHE_CONFIG`, §5.5). Clave desconocida ⇒ error al arrancar. Credenciales solo por nombre de variable de entorno. `TTL_ONLY` exige `invalidation.ttlOnly.acknowledgeStaleL1=true`. No se añaden modos solo L1 ni solo L2. Sustituye en parte a D-30, D-40 y DM-25 (fábrica explícita de `TTL_ONLY` y conexión por código). Decidido por el mantenedor (2026-12-15). | Conexión y modos por código (estado anterior): los cambios de infraestructura exigen recompilar y mezclan decisiones de despliegue con código. `TTL_ONLY` por fábrica (D-40) es más difícil de activar sin querer, pero obliga a tocar código. |
| DM-43 **DECIDIDA** (2026-12-15) | Compresión por defecto y en los perfiles. | Por defecto no hay compresión. Ningún perfil activa compresión: `BALANCED` y `LARGE_PAYLOADS` no fijan compresor. Esto sustituye a DM-31 (tabla de perfiles, §5.6) y a DM-40 en lo que decía que `LARGE_PAYLOADS` usa LZ4. La compresión se configura de forma explícita con el mapa de compresores del manager (wireId → compresor, §5.4) y se elige por caché. La regla de `wireId` 1 no cambia (§5.4). Decidido por el mantenedor (2026-12-15). | Mantener LZ4 en `BALANCED` y `LARGE_PAYLOADS` (DM-31, DM-40): compresión en el camino de los perfiles sin que el consumidor la pida. |
| DM-42 **DECIDIDA** (2026-12-10) | SBOM y procedencia de los artefactos publicados. | `release.yml` genera SBOM CycloneDX (plugin CycloneDX de Gradle, versión fijada en `libs.versions.toml`; amplía DM-3) y una atestación de procedencia con `actions/attest-build-provenance`; se publican exactamente esos artefactos, firmados en local (D-41). ADR-028. Decidido por el mantenedor (2026-12-10); las cuatro revisiones de ese día lo piden. | SBOM manual con `gradle dependencies` (sin formato estándar); sin procedencia (el binario publicado no se puede relacionar con el código). |

---

## 15. Estado del plan
- **Decisiones**: todas las de §14 están cerradas (la forma de la API de configuración y el orden de rotación, en ADR-030); cualquier cambio posterior exige un ADR nuevo (§0.6).
- **Coherencia comprobada** (2026-12-10) con un script provisional: cada prueba de ACCEPTANCE-TESTS.md tiene una sola tarea dueña que coincide con §11; cada REQ de §10 tiene pruebas; cada invariante de §6.2 tiene su prueba; las tareas de `Depende` existen y no forman ciclos; cada prueba de core y testkit se escribe en rojo exactamente una vez en la Fase R. `scripts/check-traceability.sh` (T-0.7) sustituye a ese script.
- **Estado (2026-12-19)**: Fase 0 cerrada (T-0.1 a T-0.9; PR #23 fusionado en `develop` y cierre en PR #24). Fase R: T-R.1 cerrada (PR #25 fusionado, `91f6fe0`; cierre en PR #26, `3fc3fb8`). T-R.2a cerrada (PR #28 fusionado en `develop`, squash, `fc4ceb1`; 23 de 23 pruebas en rojo). T-R.2b cerrada (PR #29 fusionado en `develop`, squash, `8d40783`; 25 de 25 pruebas en rojo). Pendiente de decisión del mantenedor (verificado contra `docs/plan/` el 2026-12-19): PLAN-DEFECT-003 (filas del Anexo A: aplicadas; falta confirmación del mantenedor registrada); PLAN-DEFECT-004 (parámetros de `FaultRule` y resultados por regla: aplicados como propuesta, sin confirmación registrada; antes de T-3.3); PLAN-DEFECT-012 (adaptador `AsyncSmartCache` sobre `SmartCache`, opción 3: T-5.5); PLAN-DEFECT-014 (formato de `compressors.<wireId>` para compresores propios y firma `smartCacheManager(settings, keyPrefix)`: T-5.1; el registro interno en T-2.7 ya está decidido); PLAN-DEFECT-015 (`maximumWeight` sin `weigher` en AT-C01: T-5.9); PLAN-DEFECT-026, punto 2 (alcance del bit 0 en AT-S04: T-4.3); PLAN-DEFECT-024 (reestimación de T-4.6a en L y de T-4.6b en M, a cargo del mantenedor); PLAN-DEFECT-027 (confirmar la lectura de las opciones de INV-I5 y UT-COORDINATOR, líneas 63-64 de ese archivo). PLAN-DEFECT-002 resuelto en el esqueleto de T-R.1 (el archivo registra la confirmación del mantenedor, sin fecha). Glide 2.6.0 aceptado por ADR-032 (firma verificada, identidad no contrastada, riesgo hasta T-11.1). Siguiente paso: T-R.2c1, T-R.2c2 y T-R.2d (pruebas en rojo) y Fase 1 (spikes con Valkey real, fuera de la suite); implementación desde T-2.1.
- **Estado (2026-12-20)**: el mantenedor aprueba las recomendaciones de PLAN-DEFECT-028 a 032. Aplicadas en §11.2 (Anexo A), en el esqueleto, en ACCEPTANCE-TESTS.md (filas de AT-K01 y AT-K04) y en los archivos de cada defecto: 028 opción A; 029 opción A (modifica PLAN-DEFECT-004); 030 opciones A y C; 031 opción A; 032 opciones A y C. INV-I4b queda pendiente (la degradación E o F no está decidida). Abierto: PLAN-DEFECT-033 (suspensión de `Hook`, comportamiento de `SmartCacheSettings.load()` sin `SMARTCACHE_CONFIG`, forma de entrada de `ManagerTestHooks`).
- **Estado (2026-12-20, PLAN-DEFECT-033 a 035)**: el mantenedor aprueba las recomendaciones de PLAN-DEFECT-033, 034 y 035. Aplicado: 033 punto 1 opción B (`Hook` con acción `suspend`; con la opción A no hay entrega de invalidación sin suspender en el testkit, ver PLAN-DEFECT-033), punto 2 opción A (`SmartCacheSettings.load()` lanza `IllegalArgumentException` si falta `SMARTCACHE_CONFIG` o si el archivo no existe), punto 3 opción A (sin cambios de código); 034 opción A (`Fail` en toda operación; AT-D01 espera `l2Errors` = 2); 035 punto 1 opción A (AT-K19 e INV-I1 pasan a T-5.3; su prueba roja va en T-R.2c2) y punto 2 opción A (`Pause` sobre `get` suspende después de aplicar la operación). Pruebas rojas escritas: AT-D01 e INV-I1b. INV-I4b sigue sin decidir (E o F en PLAN-DEFECT-032); AT-K19 e INV-I1 no se escriben todavía.
- **Estado (2026-12-21)**: el mantenedor decide PLAN-DEFECT-032 opción E para INV-I4b: la degradación se produce con la secuencia de `FaultRule` del bus (`DropNth(2)`, `DropNth(4)`, `DropNth(6)` sobre siete mensajes, tres episodios de hueco separados 7 s, con los parámetros de T-4.6a por defecto); sin símbolos nuevos en el Anexo A (detalle en PLAN-DEFECT-032). Aprobadas las dos dependencias de build de testFixtures de `smart-cache-core`: `testFixturesImplementation(project(":smart-cache-testkit"))` y `testFixturesImplementation(libs.kotlinx.coroutines.test)`. Escrita la prueba roja de INV-I4b (T-5.2b).
- **Estado (2026-12-21, cierre de T-R.2c1)**: T-R.2c1 cerrada (PR #31 fusionado en `develop`, squash, `56a9c37`; 25 de 25 pruebas en rojo; 73 RED en total). Siguiente paso: T-R.2c2 y T-R.2d (pruebas en rojo) y Fase 1 (spikes con Valkey real, fuera de la suite); implementación desde T-2.1. Pendiente de decisión del mantenedor (verificado contra `docs/plan/` el 2026-12-21): PLAN-DEFECT-003 (filas del Anexo A: aplicadas; falta confirmación del mantenedor registrada); PLAN-DEFECT-004 (parámetros de `FaultRule` y resultados por regla: aplicados como propuesta, sin confirmación registrada; PLAN-DEFECT-029 amplía el resultado de `Fail`; antes de T-3.3); PLAN-DEFECT-012 (adaptador `AsyncSmartCache` sobre `SmartCache`, opción 3: T-5.5); PLAN-DEFECT-014 (formato de `compressors.<wireId>` para compresores propios y firma `smartCacheManager(settings, keyPrefix)`: T-5.1); PLAN-DEFECT-015 (`maximumWeight` sin `weigher` en AT-C01: T-5.9); PLAN-DEFECT-026, punto 2 (alcance del bit 0 en AT-S04: T-4.3); PLAN-DEFECT-024 (reestimación de T-4.6a en L y de T-4.6b en M, a cargo del mantenedor); PLAN-DEFECT-027 (confirmar la lectura de las opciones de INV-I5 y UT-COORDINATOR, líneas 63-64 de ese archivo). Nuevos, verificados el 2026-12-21: (a) helpers de testFixtures sin fila en el Anexo A (§0.11): `ManagerHarness` (PLAN-DEFECT-030 y 033 lo nombran), `IdentityStringKeyCodec`, `MANAGER_TEST_SCHEMA_VERSION` y el enum `PopulateSkipReason` (nombre no fijado en §5.6), usados por las pruebas de T-R.2c1; `SettingsRedFixtures` y `CapturingLogger` están en el source set de test; (b) aceptación del stub dentro de `assertThrows` en AT-CFG01 a 03 (Jupiter envuelve el `NotImplementedError` en `AssertionFailedError` y la cadena de causas lo cumple según §9.3); (c) PLAN-DEFECT-028 cita «regla 7» en §9.3, pero §9.3 no tiene reglas numeradas y la regla 7 de `check-traceability.sh` es otra (listas sin rangos); el criterio encaja con §0.11 y con la regla 8 del script (stubs); corregir la cita; (d) desviación de las aserciones de la prueba de degradación de T-5.2b respecto a PLAN-DEFECT-032 (E) y a su fila de aceptación (ver T-5.2b); (e) no hay fila de aceptación en `ACCEPTANCE-TESTS.md` para `SMARTCACHE_CONFIG` no definida o con archivo inexistente (PLAN-DEFECT-033, punto 2): decidir si se añade o se deja a T-5.1. PLAN-DEFECT-028 a 035 resueltos, salvo (a) a (e). PLAN-DEFECT-002 resuelto en el esqueleto de T-R.1 (el archivo registra la confirmación del mantenedor, sin fecha). Glide 2.6.0 aceptado por ADR-032 (firma verificada, identidad no contrastada, riesgo hasta T-11.1).
- **Pendiente de ejecución real**: S-1 (CROSSSLOT, V-31), S-2 (*failover*, episodios, V-30, V-32, ACL mínima) y T-6.5. Si un resultado contradice el plan, rige §0.4.
- **Riesgos residuales aceptados**: carrera cache-aside (G1a), mensajes del canal y valores de L2 sin autenticación (G5, §7.4), *failover* con pérdida de la última escritura (G1 c); estimación por calibrar con datos reales (§11.1).
- **Excepción temporal a G0** (2026-12-10): mientras el repositorio sea privado, T-0.3 a T-0.9 avanzan sin T-0.2 cerrada; controles compensatorios y pendientes de T-0.2 en [ADR-031](docs/adr/031-excepcion-g0-repo-privado.md) (estado **Aceptado** el 2026-12-10 por el mantenedor).
