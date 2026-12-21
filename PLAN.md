# smart-cache — Plan

> Plan único, sin versiones. El plan anterior (77 tareas) queda en el historial: `git show 71f5797:PLAN.md`.
> Hasta cerrar la tarea 1, los anexos de `docs/plan/` y `RISKS.md` describen ese plan anterior y **no están vigentes**.
> Por lo mismo, `verifyRedIsRed` y `check-traceability.sh` fallan con este plan: leen la tabla de tareas anterior. El job `verify` del CI quedaría en rojo, así que este cambio y la tarea 1 van en el mismo PR.

## 1. Qué es

Una librería de caché para Kotlin y Java con una sola API y tres modos:

| Modo | Dónde guarda | Para qué |
|---|---|---|
| `local` (L1) | Memoria del proceso (Caffeine) | Una instancia, o datos que pueden diferir entre instancias |
| `remote` (L2) | Valkey (cliente GLIDE) | Compartir datos entre instancias |
| `tiered` (L1+L2) | Memoria y Valkey, con avisos por pub/sub | Lecturas muy frecuentes de datos compartidos |

Los valores se guardan en Valkey como protobuf. Quien usa la librería no escribe ningún códec.

**Fuera de la primera versión:** degradación del canal, detección de huecos y latidos, cortacircuitos configurable (§3.2 usa una regla fija), compresión, métricas, contadores y eventos, *lock* distribuido, precarga, otros formatos (JSON, Jackson), perfiles, caché de ausencias, `invalidateAll`, TTL por entrada, límite por peso, archivo de configuración, BOM y testkit publicado. Una idea nueva se anota en un issue; no entra en este plan.

**Límite de tráfico: lo pone el gateway**, no la librería (decidido por el mantenedor, 2026-12-21). La carga única por clave protege la fuente de lecturas simultáneas del mismo dato en una instancia. No la protege de muchas claves inexistentes: como `null` no se guarda, cada petición llega a la fuente.

## 2. API

```kotlin
val caches = SmartCaches.tiered(ValkeyConfig(host = "valkey.internal", password = secret), prefix = "my-app")
// SmartCaches.local()   ·   SmartCaches.remote(config, prefix)

val users = caches.cache<Long, User>("users", source = { id -> repository.find(id) }) { ttl = 10.minutes }

val user = users.get(42)   // L1 → L2 → fuente de la verdad

users.write(42) { repository.save(changed) }   // escribe en la fuente; después borra L1 y L2 y avisa
users.invalidate(42)                           // el dato cambió por otra vía
caches.close()
```

```java
SmartCachesAsync caches = SmartCaches.local().asAsync();
SmartCacheAsync<Long, User> users =
    caches.cache("users", Long.class, User.class, id -> repository.findAsync(id),
        CacheOptions.ttl(Duration.ofMinutes(10)));
CompletableFuture<User> user = users.get(42L);
CompletableFuture<User> saved = users.write(42L, () -> repository.saveAsync(changed));
```

| Opción | Por defecto | Regla |
|---|---|---|
| `ttl` | obligatoria | > 0. Vida del dato en L2; en `local`, en memoria |
| `localTtl` | el menor de `ttl` y 1 minuto | > 0 y ≤ `ttl`. Solo se admite en `tiered` |
| `outageTtl` | en `tiered`, igual que `localTtl`; en `remote`, sin valor | > 0 y ≤ `ttl`. Vida en memoria de lo que se guarda con Valkey caído (§3.2). No se admite en `local` |
| `maxEntries` | 10 000 | > 0. Entradas en memoria |
| `loadTimeout` | 30 s | > 0. Evita que una carga colgada bloquee su clave |

- **Fuente de la verdad (`source`):** obligatoria al crear la caché, en los tres modos. Es una función del consumidor, solo de lectura, que recibe la clave y devuelve el valor: un `GET` a una API externa o una consulta a la base de datos. La librería no escribe en ella por su cuenta: solo ejecuta la función que recibe `write`. Todo `get` que no encuentra el dato en la caché acude a ella; no hay lectura que se quede solo en la caché.
- **Operaciones:** `get(key)`, `write(key) { … }`, `invalidate(key)`, `put(key, value)`. Nada más.
- **`write`:** la vía normal para cambiar un dato (`POST` a una API o escritura en la base). Así la librería sabe que la fuente cambió y no espera al TTL.
  - Ejecuta la escritura una sola vez, sin reintentos, y después hace lo mismo que `invalidate(key)`. Devuelve el resultado de la escritura y no lo guarda en caché. Admite varias claves, porque la librería no puede deducir a cuáles afecta el cambio.
  - Invalida también si la escritura falla, vence o se cancela: un `POST` sin respuesta puede haberse aplicado. El error original llega a quien llama.
  - La transacción debe confirmarse **dentro** del bloque. Dentro de una transacción ya abierta se invalidaría antes de confirmar, y otra lectura podría volver a guardar el valor viejo: en ese caso se usa `invalidate` después de confirmar.
- **`invalidate`:** para ese caso y para cambios de los que el servicio se entera por otra vía (un *webhook*, un evento). Borra de L1 y L2 y, en `tiered`, avisa por pub/sub.
- **`put`:** opcional, para quien ya tiene el valor nuevo completo. Escribe solo en la caché, nunca en la fuente, y también avisa.
- **`null` de la fuente:** se devuelve y no se guarda; el siguiente `get` vuelve a consultarla.
- **Claves:** `String`, `Int`, `Long` y `UUID`, escritas con `toString()`. Otro tipo se rechaza al crear la caché.
- **Nombres de caché y `prefix`:** `[A-Za-z0-9_.-]{1,64}`. Un nombre repetido se rechaza.
- **`ValkeyConfig`:** `host`, `port` = 6379, `username`, `password`, `tls` = `true`, `cluster` = `false`, `requestTimeout` = 1 s. `toString()` no muestra la contraseña.
- **Arranque:** `remote` y `tiered` bloquean hasta conectar (y suscribirse, en `tiered`). Si Valkey no está disponible, arrancan en modo caído (§3.2). Una configuración o contraseña errónea lanza.
- **Valores en memoria:** se comparte el mismo objeto; deben ser inmutables.

### 2.1 Tipos de valor

| Tipo | Cómo se codifica |
|---|---|
| Clase Kotlin con `@Serializable` | `kotlinx-serialization-protobuf`; con genéricos (`List<User>`) desde Kotlin |
| Clase generada por `protoc` (Kotlin o Java) | Sus propios métodos |
| `String`, `ByteArray` | Bytes directos |

Cualquier otro tipo se rechaza al crear la caché en `remote` y `tiered`, con un mensaje que explica las dos opciones. En `local` no se codifica nada, así que vale cualquier clase.

Para evolucionar una clase `@Serializable`: numerar los campos con `@ProtoNumber` y dar valor por defecto a los nuevos. Límites conocidos de este formato: no admite `null` dentro de una lista, y una lista nulable vacía se lee como `null`.

## 3. Cómo funciona

Clave en Valkey: `{prefix}:{cache}:{key}`. Canal: `{prefix}:inv`. Mensaje UTF-8: `originId \n cache \n key`. El valor no lleva cabecera propia.

`marks` son 256 contadores por caché; cada clave cae en uno. `drop(key)` incrementa su contador, retira la carga en curso y borra la entrada de L1, en ese orden.

```
get(key):
  si está en L1 → devolver
  una sola carga por clave e instancia; los demás llamadores esperan el mismo resultado:
    mark = marks[key]
    leer L2 → si hay valor legible: guardarEnL1(mark) y devolver
    value = source(key) con loadTimeout;  null → devolver null
    si marks[key] cambió → devolver value sin guardar
    SET en L2 con NX (sin NX si lo que había era ilegible)
    si NX encontró otro valor → devolver value sin guardar en L1
    guardarEnL1(mark) y devolver value

guardarEnL1(mark): si marks[key] cambió, no guardar; guardar; si cambió mientras tanto, borrar

put(key, value):    drop(key); SET en L2; siempre: drop(key) y publicar aviso
invalidate(key):    drop(key); DEL en L2; siempre: drop(key) y publicar aviso
write(key, block):  ejecutar block; siempre, aunque falle o se cancele: invalidate(key); devolver o relanzar
aviso recibido:     si originId es propio, ignorar; si no, drop(key)
```

- `local`: sin L2 ni avisos; `put` guarda directamente en L1.
- `remote`: sin L1 ni avisos; se mantiene la carga única por clave.
- `put` en `tiered` no escribe en L1: la siguiente lectura trae el valor de L2. Evita que dos `put` simultáneos dejen en L1 el perdedor.
- La carga corre en un *scope* propio: cancelar a quien espera no la cancela.

### 3.1 Fallos

| Fallo | Resultado |
|---|---|
| Valkey no responde en cualquier operación | Modo caído (§3.2). La operación termina sin error |
| No se puede publicar el aviso | Aviso en el log; la operación termina bien |
| Bytes ilegibles en L2 | Se trata como ausente y se sobrescribe |
| La fuente lanza o vence `loadTimeout` | La excepción llega a todos los que esperan; no se guarda nada |

Log con `System.Logger` (sin dependencias). Nunca incluye claves, valores ni contraseñas.

### 3.2 Valkey caído

En `tiered`, una caída de Valkey deja cada instancia funcionando como una caché L1 simple, con expiración por tiempo.

**Entrada.** El primer error de conexión o `requestTimeout` en una lectura o escritura pone la instancia en modo caído. Desde ahí ninguna operación espera a Valkey; se prueba la conexión cada 5 s en segundo plano. Una sola regla, sin umbrales que configurar: el coste es que un fallo aislado también activa el modo unos segundos.

| Operación | `tiered` | `remote` |
|---|---|---|
| `get` | L1; si no está, la fuente, y se guarda en L1 con `outageTtl` | La fuente, con una sola carga por clave. Si se fijó `outageTtl`, igual que `tiered` (decisión F) |
| `put` | Guarda en L1 con `outageTtl` y anota la clave como pendiente | Anota la clave como pendiente; guarda en memoria solo si se fijó `outageTtl` |
| `invalidate`, y `write` tras escribir en la fuente | Borra de L1 y anota la clave como pendiente | Borra de memoria, si la hay, y anota la clave como pendiente |

Lo que ya estaba en L1 conserva su `localTtl`. Mientras dura la caída no hay avisos: otra instancia puede servir el valor anterior hasta que venza en su memoria.

**Recuperación**, en este orden:

1. Borrar de L2 las claves pendientes y publicar sus avisos. Se borran, no se reescriben: otra instancia pudo cambiar el dato después, y la siguiente lectura trae el valor bueno de la fuente.
2. Vaciar la memoria e incrementar todos los `marks`, para que una carga iniciada durante la caída no guarde nada.
3. Volver al modo normal, solo si no han entrado claves pendientes nuevas; si las hay, repetir desde 1. Comprobar que no quedan y cambiar de modo es una sola operación bajo el mismo cerrojo que usa quien anota. Si algo falla, se sigue en modo caído y se conservan las pendientes.

**Límites de las claves pendientes.** Viven en memoria, hasta 100 000 por instancia. Si la instancia se reinicia durante la caída, o supera ese número (se avisa en el log), L2 puede conservar el valor viejo hasta `ttl`.

### 3.3 Qué se garantiza

- **Se puede leer un dato viejo**, y siempre está acotado: hasta `localTtl` si se pierde un aviso, y hasta `ttl` + `localTtl` si una carga coincide con un `invalidate` (sobre todo de otra instancia) y vuelve a escribir el valor anterior en L2.
- Con Valkey caído, otra instancia puede servir el valor anterior hasta que venza en su memoria (`localTtl` u `outageTtl`).
- Tras un cambio hecho con Valkey caído, L2 conserva el valor viejo hasta que la instancia que hizo el cambio se recupera (unos 5 s después de volver Valkey), o hasta `ttl` si esa instancia se reinició antes.
- La pérdida de avisos es real: en una reconexión de GLIDE se midieron unos 3 s sin entregas.
- Un cambio hecho **sin pasar por `write` ni `invalidate`** (otra aplicación, o la propia API externa) no se detecta: se ve cuando vence el TTL, como mucho `ttl` + `localTtl`. Con APIs externas, `ttl` es el retraso que el servicio acepta.
- Si se usa `invalidate` directamente, debe llamarse **después** de confirmar el cambio en la fuente.
- Si el dato no admite estas ventanas, esta librería no es la adecuada para él.

### 3.4 Riesgos aceptados

Además de las ventanas de §3.3, vienen del plan anterior y siguen vigentes:

- **Seguridad de Valkey:** los valores se guardan en claro, y quien pueda escribir en las claves o en el canal de este `prefix` puede falsear datos o avisos. Se limita con TLS y permisos (ACL) por servicio, a cargo de quien opera Valkey.
- **Cambio de servidor primario en Valkey:** puede perderse el último borrado, y el valor viejo reaparece hasta `ttl`.
- **Texto con caracteres UTF-16 sueltos:** protobuf los guarda como `?`.
- **Sin revisión externa del código:** hay un solo mantenedor.

## 4. Decisiones

**Decididas por el mantenedor:** E, G y el límite de tráfico (§1). **Propuestas, pendientes de confirmar:** A, B, C, D, F y H. El resto del plan aplica la recomendación de cada una, salvo H.

**A. Avisos: pub/sub propio o caché de cliente de GLIDE.** Recomendación: **pub/sub propio**.

| | Pub/sub propio | GLIDE `serverAssisted` |
|---|---|---|
| Modo `local` | Misma L1 (Caffeine) en los tres modos | No existe: haría falta Caffeine igualmente |
| Qué guarda en memoria | Objetos ya decodificados | Respuestas crudas: se decodifica en cada lectura |
| Cambios hechos fuera de la librería | No se detectan | Sí se detectan |
| Tráfico de avisos | Solo los de este `prefix` | Todas las escrituras del servidor; el filtro por prefijo sigue abierto ([PR 7636](https://github.com/valkey-io/valkey-glide/pull/7636)) |
| Corte de conexión | Dato viejo hasta `localTtl` | Vacía la caché desde 2.7.0 ([PR 7493](https://github.com/valkey-io/valkey-glide/pull/7493)) |
| Código nuestro | Tarea 5 | Menos código |

Se elegiría `serverAssisted` si importara más detectar cambios externos que la velocidad de lectura. Exige GLIDE 2.7.0 y RESP3. Se decide antes de la tarea 5; las anteriores no cambian.

**B. Clases Java corrientes en L2.** Recomendación: **no en la primera versión**. En Java se usan clases generadas por `protoc`. Admitir cualquier POJO exigiría otra librería por reflexión (`protostuff-runtime`, última versión de 2022), con números de campo ligados al orden de declaración.

**C. Un solo módulo.** Recomendación: **sí**. El coste: el JAR de GLIDE ocupa 44 MB y también lo arrastra quien solo use `local`. Si molesta, se separa después sin cambiar la API.

**D. Verificación de dependencias.** Recomendación: conservar las sumas SHA-256 y quitar las firmas PGP, su llavero y sus scripts hasta preparar la publicación.

**E. Escritura en la fuente de la verdad: decidida por el mantenedor (2026-12-21).** `put` no escribe en la fuente. Quien define la escritura es el servicio, y después se invalidan L1 y L2 con aviso por pub/sub (decisión G).

**F. Modo `remote` con Valkey caído.** Recomendación: **ir a la fuente sin guardar en memoria**, salvo que quien implementa fije `outageTtl`. Quien elige `remote` suele hacerlo para que todas las instancias vean lo mismo. El coste: durante la caída, la fuente recibe todas las lecturas; si es una API externa con límite de peticiones, conviene fijar `outageTtl`.

**G. Operación `write`: decidida por el mantenedor (2026-12-21).** La librería debe conocer las escrituras para invalidar antes de que venza el TTL. Su comportamiento está en §2.

**H. Claves compuestas: propuesta, pendiente de confirmar.** Recomendación: `String`, `Int`, `Long` y `UUID` se convierten solos; para cualquier otro tipo, quien crea la caché debe dar una función `key`.

```kotlin
caches.cache<UserKey, User>("users", key = { "${it.tenant}:${it.id}" }, source = { … }) { ttl = 10.minutes }
```

Sin esa función, la caché no se crea. No se usa `toString()` de una clase propia, porque puede cambiar al editarla o incluir datos personales, ni sus bytes protobuf, porque la codificación no está garantizada como estable. Dos claves distintas deben dar textos distintos. Si no se confirma, vale lo que dice §2: otro tipo se rechaza.

## 5. Tareas

Una tarea = una rama desde `develop` y un PR. Las pruebas se escriben dentro de su tarea, antes del código; desaparecen la fase de pruebas en rojo, `verifyRedIsRed` y la trazabilidad. Está terminada cuando sus pruebas y `./gradlew build` pasan, el volcado ABI está al día y los commits llevan `Signed-off-by`. Si falta un dato, se corrige este archivo en el mismo PR.

Tamaño nominal: S = 0,5 días-persona, M = 1, L = 2,5.

| # | Tarea | Depende | Tamaño | Terminada cuando |
|---|---|---|---|---|
| 1 | **Limpieza** según §6: un módulo `smart-cache`, CI reducido, fuera el código y los documentos del plan anterior | — | M | `./gradlew build` y el CI pasan; ningún archivo de «Se elimina» existe; no queda ningún `TODO("T-` |
| 2 | **API y modo `local`**: interfaces, opciones, Caffeine, carga única, `marks` | 1 | M | Pasan: un `get` sin dato consulta la fuente y el siguiente no; crear una caché sin fuente no compila; 1 000 lecturas simultáneas, una carga; `null` y excepción no se guardan; vence `loadTimeout`; cancelar a uno no cancela al resto; expira por `ttl`; respeta `maxEntries`; un `invalidate` durante la carga impide guardar; tras `invalidate`, una lectura nueva no se une a la carga vieja; `write` ejecuta la escritura una vez e invalida todas sus claves si termina bien, falla o se cancela, y conserva el error original; opciones y nombres inválidos se rechazan |
| 3 | **Protobuf automático** (§2.1) | 1 | S | Ida y vuelta de cada tipo de la tabla y de `List<User>`; un campo nuevo con valor por defecto se lee en ambos sentidos; un tipo no admitido se rechaza al crear la caché |
| 4 | **Modo `remote`**: puerto `L2Store`, adaptador GLIDE, `ValkeyConfig` | 2, 3 | M | Con L2 en memoria: las filas de §3.1 sobre bytes ilegibles y fallos de la fuente. Con Valkey real: escribe, lee, `NX`, TTL y borra, en *standalone* y cluster; contraseña errónea falla al arrancar sin mostrarla |
| 5 | **Modo `tiered`**: publicación, suscripción y avisos (decisión A) | 4 | L | Con bus en memoria: un `write` o `invalidate` en A borra L2 y la L1 de A y de B, y el siguiente `get` en B consulta la fuente; aviso propio, mal formado o de caché desconocida se ignora; un aviso durante la carga impide guardar en L1; un aviso perdido caduca en `localTtl`; si falla el aviso, `put` termina bien. Con Valkey real: dos instancias, y siguen recibiendo avisos tras un corte de la suscripción |
| 6 | **Valkey caído** (§3.2) | 5 | L | Con dobles y tiempo virtual: `tiered` lee y escribe en memoria y vence en `outageTtl`; caído, no se llama a Valkey salvo la prueba periódica; al volver se borran las pendientes, se avisa y se vacía L1; una carga iniciada durante la caída no se guarda al volver; un `write` hecho caído deja su clave pendiente; un `put` durante la recuperación no se pierde; si falla la recuperación, se conservan las pendientes; `remote` con y sin `outageTtl`. Con Valkey real: parar y arrancar el servidor, y arrancar la aplicación con él parado. Confirmar que GLIDE distingue una contraseña errónea de un servidor caído |
| 7 | **Fachada Java** con `CompletableFuture` | 2, 3 | S | Prueba escrita en Java con los ejemplos de §2; la excepción de la fuente llega como causa; cancelar el futuro no cancela la carga |
| 8 | **README y ejemplos** en inglés: tres modos, Kotlin y Java, garantías de §3.3, comparación con JetCache y Redisson | 6, 7 | S | Los ejemplos compilan en el CI; cada dato de la comparación enlaza a su documentación |
| 9 | **Publicación 0.1.0** en Maven Central: POM, firma, repositorio público con `main` protegida, versión de GLIDE revisada | 8 | L | Un proyecto externo limpio, en Kotlin y en Java, usa la versión publicada en los tres modos |

Total nominal: 12 días-persona. Con el factor 1,7 del plan anterior, unos 20; aquel plan calculaba 72 y 122. La estimación no está contrastada con tareas ya hechas.

**Camino corto:** tras la tarea 2 ya hay una caché en memoria utilizable; tras la 6, los tres modos completos.

Las pruebas con Valkey real son una tarea de Gradle aparte, `valkeyTest`: usan un contenedor en el CI y fallan, no se omiten, si no hay servidor. Las de tiempo usan `runTest` y un `Ticker` derivado de su planificador.

### 5.1 Datos ya medidos que ahorran trabajo

GLIDE 2.6.0 contra Valkey 9.2.1, medido el 2026-11-28:

- `SET NX PX` devuelve `OK` la primera vez y `null` la segunda. `GlideString` conserva los bytes exactos.
- `publish` recibe primero el mensaje y después el canal.
- Tras un corte, la suscripción se recupera sola y no repite mensajes.
- Cargar la clase `BaseClient` carga la librería nativa: el modo `local` no debe tocarla, y no se puede simular con mockk.
- *Polling* y *callback* no se mezclan: aquí se usa *callback*, que debe ser breve y puede ejecutarse en paralelo.

**Prototipo (2026-12-21, fuera del repositorio):** el algoritmo de §3 y los tipos de §2.1 funcionaron en los tres modos con L2 y bus en memoria. En 3 000 rondas que forzaban la carrera entre carga e `invalidate`, L1 nunca quedó con un valor viejo que no estuviera también en L2; L2 conservó el valor viejo en 199. Es la segunda ventana de §3.3. No cubre el modo caído, GLIDE real, tiempos de expiración ni `loadTimeout`.

## 6. Qué pasa con lo que ya existe

Nada se borra hasta la tarea 1. Todo seguirá en el historial de git.

### Se conserva

| Qué | Archivos |
|---|---|
| Proyecto abierto | `LICENSE`, `NOTICE`, `CODE_OF_CONDUCT.md`, `CHANGELOG.md`, `bug_report.md`, `config.yml`, `CODEOWNERS`, `dependabot.yml` |
| Base de Gradle | *Wrapper*, `gradle.properties`, Spotless, Kover, validación de ABI |
| Reglas útiles | En `build-logic`: cabecera SPDX, higiene de datos personales y seguridad de *workflows*, con sus pruebas y su lista `allowed-doc-hosts.txt`; `scripts/check-oss-docs.sh` y su prueba |
| Decisiones | ADR 000, 004, 009, 010, 014, 031 y 032 |
| Utilidades de prueba | `assertThrowsSuspend`, `UserDto` |

### Se adapta

| Qué | Cambio | Tarea |
|---|---|---|
| `smart-cache-core` | Pasa a ser el único módulo, `smart-cache` | 1 |
| Catálogo de versiones, `settings.gradle.kts`, `build.gradle.kts`, convención de Kotlin, `.gitignore` | Solo lo que usa un módulo; añadir Caffeine, protobuf y `.kotlin/` | 1 |
| `ci.yml` | JDK 11, 17 y 21; fuera los jobs `jackson3` y `verify`; ejecutar también al fusionar en `develop` | 1 |
| `verification-metadata.xml` y su script | Decisión D | 1 |
| `CONTRIBUTING.md`, `SECURITY.md`, `MAINTAINERS.md`, plantilla de PR, `feature_request.md`, `check-ci-governance.sh`, ADR 007 y 027 | Quitar referencias al proceso anterior | 1 |
| `SmartCacheApi.kt`, `Config.kt`, `Exceptions.kt`, `AsyncApi.kt` | Reducir a §2 | 2 y 7 |
| `CaffeineLocalCache.kt`; `SingleFlight` e `InvalidationTracker` de `InternalApi.kt` | Implementar en su versión simple | 2 |
| `L2Store` e `InvalidationBus` de `Spi.kt` | Pasan a internos, sin `deleteByPrefix` | 4 y 5 |
| `ValkeyConnection.kt`, `ValkeyPort.kt` | Se reducen a `ValkeyConfig` y un adaptador | 4 |
| `InMemoryL2Store`, `InMemoryBusHub`, `FaultyL2Store` | Dobles internos de prueba, sin módulo propio | 4, 5 y 6 |
| `FakeSourceOfTruth`, `VirtualClock`, `ManagerFixtures` | Un único harness con reloj derivado de `runTest` | 2 |

Pruebas en rojo que se reescriben sobre la API nueva (la idea sirve; el código cambia):

| Tarea | Pruebas |
|---|---|
| 2 | AT-K01, K03, K04, K05, K06, K07, K08, K14; AT-C01, C02, C03; INV-I6; UT-LOCALCACHE, UT-SINGLEFLIGHT, UT-TRACKER |
| 3 | AT-K11, UT-CODECS |
| 4 | AT-K15, K17 (solo bytes ilegibles), K18; INV-I8; CT-L2-IM |
| 5 | INV-I1b, CT-BUS-IM |
| 6 | AT-D01 |
| 7 | UT-JAVA-FACADE, AT-J05, J06, J07 |

De ellas, AT-K05, AT-C02 e INV-I1b tienen los defectos que encontró la auditoría: se corrigen al reescribirlas.

### Se elimina (tarea 1)

| Qué | Motivo |
|---|---|
| Módulos `bom`, `jackson2`, `jackson3`, `kotlinx`, `compression`, `opentelemetry`; y `valkey` y `testkit` tras mover lo aprovechable | Un solo módulo y un solo formato |
| `Events.kt`, `Stats.kt`, `Codecs.kt`, `SmartCacheDefaults.kt` y el resto de `InternalApi.kt` (coordinador, latidos, sobre, formato de cable, publicador) | Funciones fuera de alcance |
| Las demás pruebas en rojo y sus fixtures: coordinador, publicador, sobre, cable y su corpus, perfiles, compresión, configuración por archivo, peso, degradación, `FAIL_CLOSED` | Prueban funciones fuera de alcance |
| En `build-logic`: reglas de varios módulos, POM, tamaño del JAR y pruebas en rojo | Vigilaban una estructura que desaparece |
| `check-traceability.sh`, `expand-gradle-trust.sh`, `flaky-check.sh` y sus pruebas; llavero PGP | Proceso anterior; decisión D |
| `ACCEPTANCE-TESTS.md`, `TRACEABILITY.md`, `RISKS.md`, `unsigned-dependencies.md`, plantilla `plan_defect.md` | Sustituidos por §3.3, §3.4, §4 y §5 |
| Los 35 `PLAN-DEFECT` | Ver abajo |

**Defectos abiertos del plan anterior:** los nueve pendientes (003, 004, 012, 014, 015, 024, 026, 027 y los supuestos de 006) y las notas (a) a (e) del último estado se cierran sin decisión, porque desaparece lo que discutían. Solo dos dejan algo vigente: 006 queda resuelto en §2 (las claves usan `toString()`), y 012 en la tarea 7 (la fachada Java envuelve una caché ya creada).
