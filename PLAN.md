# smart-cache — Plan

> Plan único, sin versiones. El plan anterior (77 tareas) queda en el historial: `git show 71f5797:PLAN.md`.

## 1. Qué es

Una librería de caché para Kotlin y Java con una sola API y tres modos:

| Modo | Dónde guarda | Para qué |
|---|---|---|
| `local` (L1) | Memoria del proceso (Caffeine) | Una instancia, o datos que pueden diferir entre instancias |
| `remote` (L2) | Valkey (cliente GLIDE) | Compartir datos entre instancias |
| `tiered` (L1+L2) | Memoria y Valkey, con avisos por pub/sub | Lecturas muy frecuentes de datos compartidos |

Los valores se guardan en Valkey como protobuf. Quien usa la librería no escribe ningún códec.

**Fuera de la primera versión:** degradación del canal, detección de huecos y latidos, cortacircuitos configurable (§3.2 usa una regla fija), compresión, métricas, contadores y eventos, *lock* distribuido, precarga, otros formatos (JSON, Jackson), perfiles, caché de ausencias, `invalidateAll`, TTL por entrada, límite por peso, elección de la base de datos de Valkey (se usa la 0), archivo de configuración, BOM y testkit publicado. Una idea nueva se anota en un issue; no entra en este plan.

**Límite de tráfico: lo pone el gateway**, no la librería (decidido por el mantenedor, 2026-12-21). La carga única por clave protege la fuente de lecturas simultáneas del mismo dato en una instancia. No la protege de muchas claves inexistentes: como `null` no se guarda, cada petición llega a la fuente.

## 2. API

```kotlin
val caches = SmartCaches.tiered(ValkeyConfig.host("valkey.internal").withPassword(secret), prefix = "my-app")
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
| `ttl` | obligatoria | > 0 y finito (`Duration.INFINITE` se rechaza en los tres modos). Vida del dato en L2; en `local`, en memoria |
| `localTtl` | el menor de `ttl` y 1 minuto | > 0 y ≤ `ttl`. Solo se admite en `tiered` |
| `outageTtl` | en `tiered`, igual que `localTtl`; en `remote`, sin valor | > 0 y ≤ `ttl`. Vida en memoria de lo que se guarda con Valkey caído (§3.2). No se admite en `local` |
| `maxEntries` | 10 000 | > 0. Entradas en memoria |
| `loadTimeout` | 30 s | > 0. Evita que una carga colgada bloquee su clave. Mide solo la consulta a la fuente, no la lectura ni la escritura en Valkey (las acota `requestTimeout`) |

- **Fuente de la verdad (`source`):** obligatoria al crear la caché, en los tres modos. Es una función del consumidor, solo de lectura, que recibe la clave y devuelve el valor: un `GET` a una API externa o una consulta a la base de datos. La librería no escribe en ella por su cuenta: solo ejecuta la función que recibe `write`. Todo `get` que no encuentra el dato en la caché acude a ella; no hay lectura que se quede solo en la caché.
- **Operaciones:** `get(key)`, `write(key) { … }`, `invalidate(key)`, `put(key, value)`. Nada más.
- **`write`:** la vía normal para cambiar un dato (`POST` a una API o escritura en la base). Así la librería sabe que la fuente cambió y no espera al TTL.
  - Ejecuta la escritura una sola vez, sin reintentos, y después hace lo mismo que `invalidate(key)`. Devuelve el resultado de la escritura y no lo guarda en caché. Admite varias claves, porque la librería no puede deducir a cuáles afecta el cambio.
  - Invalida también si la escritura falla, vence o se cancela: un `POST` sin respuesta puede haberse aplicado. El error original llega a quien llama.
  - La transacción debe confirmarse **dentro** del bloque. Dentro de una transacción ya abierta se invalidaría antes de confirmar, y otra lectura podría volver a guardar el valor viejo: en ese caso se usa `invalidate` después de confirmar.
- **`invalidate`:** para ese caso y para cambios de los que el servicio se entera por otra vía (un *webhook*, un evento). Borra de L1 y L2 y, en `tiered`, avisa por pub/sub.
- **`put`:** opcional, para quien ya tiene el valor nuevo completo. Escribe solo en la caché, nunca en la fuente, y también avisa.
- **`null` de la fuente:** se devuelve y no se guarda; el siguiente `get` vuelve a consultarla.
- **Claves:** `String`, `Int`, `Long` y `UUID` se escriben con `toString()`. Cualquier otro tipo exige una función `key` al crear la caché; sin ella, se rechaza (decisión H). Una clave vacía, o con un *surrogate* UTF-16 suelto (media pareja; en UTF-8 sería `?` y dos claves compartirían entrada), lanza `IllegalArgumentException` en todos los modos y operaciones, antes de tocar la fuente, la memoria, Valkey o el canal; `write` no ejecuta el bloque. Una pareja válida (un emoji) se admite. El mensaje no lleva la clave.
- **Cierre:** `close()` espera como mucho 5 s a que los cambios ya pedidos lleguen a Valkey (§3.2), en `tiered` además como mucho 0,5 s a retirar su suscripción, y se puede repetir. Después, cualquier operación lanza `IllegalStateException`, y `write` no ejecuta la escritura.
- **Errores propios:** `SmartCacheException` y sus subclases `LoadTimeoutException` e `InvalidationFailedException` (§3.1). Los de la fuente y los de `write` llegan sin envolver, salvo una `CancellationException` de la fuente que no venga de `close()` ni de `loadTimeout` (un `withTimeout` dentro de ella o una fuente que cancela su propia carga): llega como `SmartCacheException` con la original como causa (§3.1). La de `write` no se envuelve, porque el bloque corre en la corrutina de quien llama. La cancelación de quien llama tampoco se envuelve.
- **Nombres de caché y `prefix`:** `[A-Za-z0-9_.-]{1,64}`, solo ASCII (forman las claves de Valkey, el canal y los avisos; un *surrogate* no pasa). Un nombre repetido se rechaza. El mensaje no lleva el valor.
- **`ValkeyConfig`:** se crea con `ValkeyConfig.host(host)` y es inmutable: cada `with...` devuelve otra instancia. Valores por defecto: `port` = 6379, sin usuario ni contraseña, `tls` = `true`, `cluster` = `false`, `requestTimeout` = 1 s. El usuario solo se fija junto con la contraseña (`withCredentials`), así que no existe "usuario sin contraseña"; `withPassword` después cambia solo la contraseña y conserva el usuario. `withPassword(null)` es "sin contraseña" (una variable de entorno sin definir se puede pasar tal cual); con usuario fijado lanza `IllegalArgumentException`. Un valor inválido lanza `IllegalArgumentException` en la llamada que lo fija. `toString()` no muestra la contraseña. `requestTimeout` debe ser > 0; por encima de `Integer.MAX_VALUE` ms (unos 24,8 días, lo más que admite GLIDE) se recorta a ese valor, para que ninguna orden espere a Valkey sin límite.
- **Arranque:** `remote` y `tiered` bloquean hasta que Valkey responde (y confirma la suscripción, en `tiered`) o hasta comprobar que no responde. Si no responde, arrancan en modo caído (§3.2), con un aviso `WARNING` en el log que dice qué revisar (*host*, puerto, TLS y permisos ACL), sin contraseña ni usuario. Una contraseña errónea, o ninguna cuando el servidor la pide (`NOAUTH`), lanza `SmartCacheException` con solo el nombre de la clase del error. Cómo se distingue (GLIDE 2.6.0 da el mismo tipo de error al conectar en los dos casos; medido con Valkey 9.2.1):
  - *Standalone:* el cliente conecta de forma perezosa y la primera orden es un `PING`. Un `TimeoutException` es "no responde"; un `RequestException`, "rechaza". Un *host*, un puerto o un TLS erróneos parecen Valkey caído: arrancan en modo caído y el aviso del log lo indica. El cliente lleva un `connectionTimeout` de `requestTimeout` + 1 s (por defecto GLIDE abandona cada intento a los 2 s con `RequestException`), así que un servidor que acepta TCP y no responde es "no responde" y el arranque lo espera hasta `requestTimeout`. Si la conexión falla, GLIDE abandona tras unos segundos con `RequestException`: por eso el `PING` y la suscripción que fallan así prueban además la dirección por TCP, como en cluster; si no contesta, es "no responde". Con un `requestTimeout` de más de unos 5 s, algo que acepta TCP y luego cierra o contesta otra cosa (un proxy delante de un servidor caído) lanza (medido: con 5 s arranca en modo caído; con 30 s lanza a los 5 o 6 s).
  - *Cluster:* antes de crear el cliente se prueba por TCP cada dirección a la que resuelve `host`, en `port`, con `requestTimeout` como límite cada una. Si ninguna contesta, arranca en modo caído sin cliente, y el cliente se crea en la recuperación. Si alguna contesta y el cliente no conecta, lanza `SmartCacheException`. Por eso, en cluster, un TLS erróneo lanza en vez de arrancar caído, y un nodo que acepta TCP pero tarda más de 30 s en responder (arrancando o saturado) también lanza.
- **Permisos de Valkey (ACL), medidos con Valkey 9.2.1 y GLIDE 2.6.0** (el `ACL SETUSER` del README incluye `UNSUBSCRIBE`, que solo usa el cierre de `tiered`: sin él todo funciona, pero cada `close()` deja una línea `ERROR` de GLIDE y tarda unos 0,5 s más): el usuario necesita `PING` e `INFO` (GLIDE ejecuta `INFO` al conectar), y `GET`, `SET` y `DEL` sobre las claves `prefix:*`. En `tiered`, además, `PUBLISH`, `SUBSCRIBE` y `UNSUBSCRIBE` sobre el canal `prefix:inv`. En cluster, además, `CLUSTER SLOTS`, concedido en cada nodo; sin él, el arranque lanza `SmartCacheException` (medido en la tarea 8; lo fija `ReadmeAclTest`).
  - Sin `INFO` o sin `PING`, el arranque lanza `SmartCacheException`. Un usuario con solo `GET`, `SET`, `DEL`, `PUBLISH`, `SUBSCRIBE` y `PING` no basta, porque le falta `INFO`.
  - Sin acceso a las claves, arranca, pero cada orden falla como "Valkey rechaza la orden" (§3.1).
  - En `tiered`, sin `SUBSCRIBE` o sin acceso al canal, Valkey no confirma la suscripción y GLIDE da `TimeoutException`: la instancia se queda en modo caído, con el aviso del log, mientras no cambien los permisos. Sin `PUBLISH` en el canal, los avisos fallan y se registran (§3.1).
- **Valores en memoria:** se comparte el mismo objeto; deben ser inmutables.

### 2.1 Tipos de valor

| Tipo | Cómo se codifica |
|---|---|
| Clase Kotlin con `@Serializable` | `kotlinx-serialization-protobuf`; con genéricos (`List<User>`) desde Kotlin |
| Clase generada por `protoc` (Kotlin o Java) | Sus propios métodos |
| `String`, `ByteArray` | Bytes directos |

Cualquier otro tipo se rechaza al crear la caché en `remote` y `tiered`, con un mensaje que explica las dos opciones. En `local` no se codifica nada, así que vale cualquier clase.

Para evolucionar una clase `@Serializable`: numerar los campos con `@ProtoNumber` y dar valor por defecto a los nuevos. Límites conocidos de este formato: no admite `null` dentro de una lista, y una lista nulable vacía se lee como `null`.

### 2.2 Firmas públicas

Paquete `io.github.edgar2701.smartcache`. Lo que no está aquí es `internal`.

```kotlin
public class SmartCaches : AutoCloseable {                       // constructor internal
    public inline fun <reified K : Any, reified V : Any> cache(
        name: String,
        noinline key: ((K) -> String)? = null,
        noinline source: suspend (K) -> V?,
        noinline options: CacheOptionsBuilder.() -> Unit,
    ): SmartCache<K, V>
    public fun asAsync(): SmartCachesAsync                       // tarea 7
    override fun close()

    public companion object {                                    // las tres con @JvmStatic
        public fun local(): SmartCaches
        public fun remote(config: ValkeyConfig, prefix: String): SmartCaches   // tarea 4
        public fun tiered(config: ValkeyConfig, prefix: String): SmartCaches   // tarea 5
    }
}

public interface SmartCache<K : Any, V : Any> {
    public suspend fun get(key: K): V?
    public suspend fun <R> write(key: K, vararg otherKeys: K, block: suspend () -> R): R
    public suspend fun invalidate(key: K)
    public suspend fun put(key: K, value: V)
}

public open class SmartCacheException(message: String, cause: Throwable? = null) : RuntimeException
public class LoadTimeoutException(message: String) : SmartCacheException
public class InvalidationFailedException(message: String) : SmartCacheException   // sin resultado, claves ni valores

public class CacheOptionsBuilder {                               // kotlin.time.Duration
    public var ttl: Duration?; public var localTtl: Duration?; public var outageTtl: Duration?
    public var maxEntries: Long; public var loadTimeout: Duration
}

public class ValkeyConfig {                                      // constructor privado; inmutable
    public fun withPort(port: Int): ValkeyConfig
    public fun withPassword(password: String?): ValkeyConfig
    public fun withCredentials(username: String, password: String): ValkeyConfig
    public fun withTls(tls: Boolean): ValkeyConfig
    public fun withCluster(cluster: Boolean): ValkeyConfig
    public fun withRequestTimeout(requestTimeout: java.time.Duration): ValkeyConfig

    public companion object {                                    // con @JvmStatic
        public fun host(host: String): ValkeyConfig
    }
}
```

Para Java (tarea 7), con `CompletableFuture`:

```kotlin
public interface SmartCachesAsync : AutoCloseable {
    public fun <K : Any, V : Any> cache(name: String, keyType: Class<K>, valueType: Class<V>,
        source: Function<in K, out CompletionStage<out V?>>, options: CacheOptions): SmartCacheAsync<K, V>
    // y una sobrecarga con `key: Function<in K, String>` después de `valueType`
}

public interface SmartCacheAsync<K : Any, V : Any> {
    public fun get(key: K): CompletableFuture<V?>
    public fun <R> write(key: K, block: Supplier<out CompletionStage<out R>>): CompletableFuture<R>
    public fun <R> writeAll(keys: Collection<K>, block: Supplier<out CompletionStage<out R>>): CompletableFuture<R>
    public fun invalidate(key: K): CompletableFuture<Void>
    public fun put(key: K, value: V): CompletableFuture<Void>
}

public class CacheOptions {                                      // inmutable, java.time.Duration
    // CacheOptions.ttl(d).withLocalTtl(d).withOutageTtl(d).withMaxEntries(n).withLoadTimeout(d)
}
```

## 3. Cómo funciona

Clave en Valkey: `prefix:cache:key`, sin llaves (aquí `{prefix}`, `{cache}` y `{key}` son marcadores; sin llaves no hay *hash tags* de cluster). Canal: `prefix:inv`. Mensaje UTF-8: `originId \n cache \n key`. El valor no lleva cabecera propia.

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

- `local`: sin L2 ni avisos; `put` guarda directamente en L1. Como `put` escribe en L1, comprobar la marca y guardar en L1 (`guardarEnL1`) es un solo paso bajo el cerrojo de esa marca, igual que `drop` y `put`: la segunda comprobación de `guardarEnL1` borraría el valor de un `put` concurrente.
- `remote`: sin L1 ni avisos; se mantiene la carga única por clave.
- `put` en `tiered` no escribe en L1: la siguiente lectura trae el valor de L2. Evita que dos `put` simultáneos dejen en L1 el perdedor.
- La carga corre en un *scope* propio: cancelar a quien espera no la cancela.
- Un `get` que llega justo al terminar una carga (ya no encontró el dato en L1 y la carga se retiró antes de que se uniera a ella) empieza otra, que puede volver a consultar la fuente: en `local` la consulta; en `tiered` lee antes L2 y solo la consulta si allí no hay un valor legible (con Valkey caído, va a la fuente). En `remote`, sin L1 en modo normal, toda lectura posterior a una carga lee antes L2. La carga anterior ya había terminado (si venció `loadTimeout`, su consulta a la fuente puede seguir en curso), y esto no añade ninguna ventana de dato viejo a las de §3.3.

### 3.1 Fallos

| Fallo | Resultado |
|---|---|
| Valkey no responde en cualquier operación | Modo caído (§3.2). La operación termina sin error |
| Valkey rechaza la orden (permisos o datos: `RequestException` de GLIDE en *standalone*, o en cluster con alguna semilla que contesta por TCP) | No es modo caído; se registra con el nombre de la clase. En una carga, se usa la fuente y L1 no guarda el valor si L2 no lo tiene; en `put`, `invalidate` y `write`, `SmartCacheException` después de intentarlo, y en `tiered` se publica el aviso igualmente; salvo el rechazo de GLIDE por su límite de peticiones, que no llegó a enviarse y se trata como falta de respuesta (§3.2). En `write` y `writeAll`, si el bloque terminó bien, es `InvalidationFailedException`: la fuente ya está escrita; si el bloque falló o se canceló, llega su error, con la `SmartCacheException` como *suppressed*. `local` no la lanza |
| No se puede publicar el aviso | Aviso en el log; la operación termina bien |
| El valor no se puede codificar | Tras una carga: se devuelve sin guardarlo, con aviso en el log. En `put`: `SmartCacheException` |
| Bytes ilegibles en L2 | Se trata como ausente y se sobrescribe |
| La fuente lanza o vence `loadTimeout` (cuenta solo la llamada a la fuente) | La excepción (`LoadTimeoutException` si venció) llega a todos los que esperan. Si lanza, no se guarda nada. Si vence justo cuando la fuente responde, la carga puede haber pasado ya la comprobación de la marca y enviar su `SET NX` a L2 (sin `NX` si los bytes eran ilegibles) con el valor recién leído, y L1 puede guardarlo o no según quién gane el empate. En ambos casos es el valor recién leído de la fuente: no deja datos viejos |
| La fuente lanza `CancellationException` que no viene de `close()` ni de `loadTimeout`, también si la fuente cancela su propia carga | Llega a todos los que esperan como una misma `SmartCacheException`, con la original como causa; no se guarda nada. Si se cancela quien espera, recibe su propia `CancellationException`, sin envolver, y la carga sigue |

Log con `System.Logger` (sin dependencias). Nunca incluye claves, valores ni contraseñas.

### 3.2 Valkey caído

En `tiered`, una caída de Valkey deja cada instancia funcionando como una caché L1 simple, con expiración por tiempo.

**Entrada.** El primer error de conexión o `requestTimeout` en una lectura, una escritura o un aviso pone la instancia en modo caído, también al arrancar (§2). Desde ahí ninguna operación espera a Valkey; se prueba la conexión cada 5 s en segundo plano (`PING` y, en `tiered`, la suscripción si falta). Una sola regla, sin umbrales que configurar: el coste es que un fallo aislado también activa el modo unos segundos. Un aviso `WARNING` en el log al entrar y un `INFO` al salir. Si la prueba falla por otra causa (Valkey rechaza el `PING` o la suscripción, el cliente del cluster no conecta aunque una semilla contesta, o una excepción inesperada), se registra un `WARNING` con el nombre de la clase, una vez por clase y por caída, y se sigue probando: puede ser permanente, por ejemplo una contraseña o un permiso cambiados. La prueba sobrevive a cualquier fallo; solo `close()` la para.

El error se clasifica por su tipo en GLIDE, nunca por su mensaje. `TimeoutException`, `ConnectionException`, `ClosingException` y `CircuitBreakerException` son "no responde". `RequestException` es "rechaza la orden" (§3.1), salvo el rechazo por el límite de peticiones (abajo). En cluster, con el cluster parado, GLIDE da `RequestException` ("connection in recovery") al instante (medido). Por eso un `RequestException` en cluster hace la prueba TCP de las semillas de §2, una sola a la vez: las órdenes que fallan juntas esperan la misma prueba. Si ninguna semilla contesta, es modo caído; si alguna contesta, es un fallo de esa orden. Un `put`, `invalidate` o `write` cuya orden no recibe respuesta queda pendiente: pudo aplicarse o no.

**Límite de peticiones en vuelo** (`RequestLimiter`, interno). Por encima de su límite, GLIDE rechaza una orden sin enviarla, con el mismo tipo `RequestException` que un rechazo de Valkey. Para no llegar ahí, una instancia tiene como mucho 500 peticiones sin completar; las demás esperan en una cola y se entregan a GLIDE en su orden (no es el orden en que Valkey las aplica, §5.1), y quien completa una envía la siguiente, sin depender de que la corrutina que la pidió tenga hilo. El turno dura hasta que GLIDE completa la petición. Una lectura, escritura o aviso sin respuesta avisa al modo caído antes de soltar su turno, y lo que esperaba vuelve a mirarlo: no se envía y no espera otro vencimiento. La prueba cada 5 s y la recuperación no ocupan turno ni esperan en la cola; un `DEL` de la recuperación sí espera a la escritura sin completar de su clave (abajo). Si aun así GLIDE rechazara una orden, se reconoce por el punto de GLIDE que lanza la excepción (no por su mensaje) y cuenta como no enviada, no como rechazada: un borrado queda pendiente. Con Valkey sano pero lento, la espera de turno crece con la cola; ni `requestTimeout` ni `loadTimeout` la cuentan.

**Una sola escritura sin completar por clave.** Como GLIDE no conserva el orden (§5.1), no se le entrega un `SET` o `DEL` de una clave de Valkey mientras otro de la misma siga sin completar, tampoco los de la recuperación. El que espera no ocupa turno ni retrasa a otras claves, no depende del hilo de quien llama y cuenta para `close()`; al salir de la espera vuelve a mirar el modo caído, y en él no se envía: la clave queda pendiente. El `SET NX` de una carga no espera (§3.3 ya cubre su ventana). El coste: las escrituras de una misma clave van de una en una, cada una un viaje de ida y vuelta, y si se sostienen más deprisa que una por viaje la espera crece sin límite; las demás claves no esperan. Medido con Valkey sano y local: 20 000 `invalidate` a la vez de una clave tardan entre 11,3 y 12,6 s (entre 0,7 y 1,3 s sin la retención).

**Una orden dada no se cancela.** Desde que `put`, `invalidate` o `write` piden su `DEL`, `SET` o aviso, se envía aunque quien llama se cancele (`withTimeout`, `cancel` de un futuro de Java). En la fachada Java, cancelar el futuro de `put` o `invalidate`, también antes de que la operación haya empezado, no la detiene: se ejecuta en un hilo de la librería. En `put` e `invalidate`, quien llama recibe su `CancellationException` en el acto; lo que sigue (borrar de memoria, avisar, anotar la clave como pendiente si no hay respuesta) ocurre cuando la orden termina. Una orden que falla cuando quien la pidió ya no espera se registra con un `WARNING` con los nombres de las clases. Un `put` cuyo `SET` no tiene respuesta, cancelado o no, solo deja su valor en L1 si nadie cambió la marca de su clave mientras tanto; como cada marca agrupa varias claves (256 por caché), un cambio de otra clave del mismo grupo también lo impide. Un aviso que no sale porque la instancia entra en modo caído deja su clave pendiente, sin línea de log por clave.

**`close()` en `tiered`.** Antes de cerrar el cliente retira la suscripción (`unsubscribeLazy`, sin turno en el limitador) y, si no está en modo caído, espera como mucho 0,5 s a que GLIDE diga que ya no está suscrito. Sin eso, GLIDE 2.6.0 intenta resuscribir con el cliente ya destruido y escribe un `ERROR` en la salida estándar en cada cierre. No usa el `unsubscribe` bloqueante: sin el permiso `UNSUBSCRIBE` escribiría una línea por reintento. Si el plazo se agota sin confirmación, queda una línea `DEBUG`.

**`close()`.** Antes de cerrar el cliente espera, como mucho 5 s y bloqueando el hilo, a que lo ya pedido llegue a Valkey. No siempre basta, tampoco con Valkey sano: las escrituras en espera de una clave muy escrita van de una en una y pueden no salir todas. Las que no salen terminan sin error. Cuenta todas las claves de un `write` desde que empieza a invalidar: sus `DEL` se piden todos a la vez, sin esperar la respuesta de uno para pedir el siguiente. Si no basta, o quedan claves pendientes de una caída, registra un solo `WARNING` con el número de claves (sin ellas; cuenta claves y no órdenes, así que puede ser mucho menor que lo que no se envió): Valkey puede conservar sus valores viejos hasta `ttl`. Un cambio que llega después (el bloque de un `write` que termina tras `close()`) no se envía y se avisa una vez, si `close()` no avisó ya. Un aviso a las demás instancias que no se puede publicar después de `close()` se registra también, una vez, si `close()` no avisó ya. La excepción es un `invalidate` o `put` de la fachada Java cuyo futuro se canceló y que no había empezado cuando se llamó a `close()`: no envía ni registra nada. Cerrar no activa el modo caído.

| Operación | `tiered` | `remote` |
|---|---|---|
| `get` | L1; si no está, la fuente, y se guarda en L1 con `outageTtl` | La fuente, con una sola carga por clave. Si se fijó `outageTtl`, igual que `tiered` (decisión F) |
| `put` | Guarda en L1 con `outageTtl` y anota la clave como pendiente | Anota la clave como pendiente; guarda en memoria solo si se fijó `outageTtl` |
| `invalidate`, y `write` tras escribir en la fuente | Borra de L1 y anota la clave como pendiente | Borra de memoria, si la hay, y anota la clave como pendiente |

Lo que ya estaba en L1 conserva su `localTtl`. Mientras dura la caída no hay avisos: otra instancia puede servir el valor anterior hasta que venza en su memoria. En `remote`, la memoria solo existe si se fijó `outageTtl` y solo se lee durante la caída.

**Recuperación**, en este orden:

1. Borrar de L2 las claves pendientes y publicar sus avisos. Se borran, no se reescriben: otra instancia pudo cambiar el dato después, y la siguiente lectura trae el valor bueno de la fuente.
2. Incrementar todos los `marks`, cada uno bajo el cerrojo de su marca, y después vaciar la memoria, para que una carga iniciada durante la caída no guarde nada.
3. Volver al modo normal, solo si no han entrado claves pendientes nuevas; si las hay, repetir desde 1. Comprobar que no quedan y cambiar de modo es una sola operación bajo el mismo cerrojo que usa quien anota. Si algo falla, se sigue en modo caído y se conservan las pendientes.

Si la instancia arrancó caída, en `tiered` se suscribe en la recuperación, después del `PING` y antes del paso 1. Si la suscripción falla, sigue caída. En cluster arrancado caído, el cliente se crea en la recuperación, cuando contesta una semilla. En el paso 1, si Valkey no responde, se para y las claves que faltan vuelven a pendientes. Si rechaza el `DEL` o el aviso de una clave (permisos), se registra y esa clave se da por terminada: en modo normal fallaría igual.

**Un solo primario caído en cluster** (medido con GLIDE 2.6.0, tres primarios sin réplicas):
- Las órdenes a las claves de ese primario vencen (`TimeoutException`), así que la instancia entera entra en modo caído. A los pocos segundos el cluster pasa a `CLUSTERDOWN` y vencen las de todos los primarios.
- Las lecturas van a memoria y a la fuente. `put`, `invalidate` y `write` terminan sin error y sus claves quedan pendientes.
- El `PING` de la prueba sigue respondiendo, así que la recuperación lo intenta cada 5 s. Mientras haya claves pendientes de ese primario, su `DEL` vence y la instancia sigue caída; sin pendientes, vuelve a modo normal y entra de nuevo con la siguiente orden que venza: un aviso al entrar y otro al salir por cada vez.
- Cuando el primario vuelve, la recuperación borra las pendientes. La ventana de dato viejo es la de cualquier caída (§3.3).
- Si en lugar de vencer una orden diera `RequestException` con las semillas contestando, sería un fallo de esa orden. El llamante recibe `SmartCacheException`, la clave no queda pendiente (en `tiered` se publica el aviso igualmente) y L2 puede conservar el valor viejo hasta `ttl` (y otra instancia servirlo hasta `ttl` + `localTtl`). Lo cubren pruebas con dobles; con Valkey real no se observó.

**Límites de las claves pendientes.** Viven en memoria, hasta 100 000 por instancia. Si la instancia se reinicia durante la caída, o supera ese número (se avisa en el log), L2 puede conservar el valor viejo hasta `ttl`.

**La recuperación puede no terminar con escrituras sostenidas.** Las pendientes se borran una a una (`DEL` y aviso) y, mientras entren otras nuevas, se repite el paso 1. Medido en `tiered`, con un objetivo de 1 000 invalidaciones por segundo: la instancia seguía caída 40 s después de volver Valkey, con L1 vaciándose en cada vuelta, y se recuperó en los 8 s siguientes a parar las escrituras. No se midió en `remote` ni con otros ritmos. En 0.1.0 se deja así.

### 3.3 Qué se garantiza

- **Se puede leer un dato viejo**, y siempre está acotado: hasta `localTtl` si se pierde un aviso, y hasta `ttl` + `localTtl` si una carga coincide con un `invalidate` (sobre todo de otra instancia) y vuelve a escribir el valor anterior en L2.
- Con Valkey caído, otra instancia puede servir el valor anterior hasta que venza en su memoria (`localTtl` u `outageTtl`).
- Tras un cambio hecho con Valkey caído, L2 conserva el valor viejo hasta que la instancia que hizo el cambio se recupera (unos 5 s después de volver Valkey), o hasta `ttl` si esa instancia se reinició antes.
- La pérdida de avisos es real: en una reconexión de GLIDE se midieron unos 3 s sin entregas.
- Un cambio hecho **sin pasar por `write` ni `invalidate`** (otra aplicación, o la propia API externa) no se detecta: se ve cuando vence el TTL, como mucho `ttl` + `localTtl`. Con APIs externas, `ttl` es el retraso que el servicio acepta.
- **Un `put` puede perderse** si en L2 había bytes ilegibles: la carga que los encontró hace `SET` sin `NX` y, si su `SET` llega después del del `put` (de otra instancia, o de la misma si la carga ya había comprobado su marca), L2 guarda el valor que la carga leyó de la fuente en lugar del del `put`, hasta `ttl`. En `tiered`, esa carga no lo deja en L1 (si es de la instancia del `put`, su marca cambió; si es de otra, el aviso del `put` lo borra, salvo que se pierda), pero cualquier instancia, también la de la carga y la del `put`, puede leerlo después de L2 y servirlo de L1: en total, hasta `ttl` + `localTtl`. Lo fijan pruebas de regresión en `remote` y `tiered`.
- Si se usa `invalidate` directamente, debe llamarse **después** de confirmar el cambio en la fuente.
- Si el dato no admite estas ventanas, esta librería no es la adecuada para él.

### 3.4 Riesgos aceptados

Además de las ventanas de §3.3, vienen del plan anterior y siguen vigentes:

- **Seguridad de Valkey:** los valores se guardan en claro, y quien pueda escribir en las claves o en el canal de este `prefix` puede falsear datos o avisos. Se limita con TLS y permisos (ACL) por servicio, a cargo de quien opera Valkey.
- **Cambio de servidor primario en Valkey:** puede perderse el último borrado, y el valor viejo reaparece hasta `ttl`.
- **Valores con caracteres UTF-16 sueltos:** protobuf los guarda como `?`. Solo afecta a los valores: las claves con un *surrogate* suelto se rechazan (§2).
- **Sin revisión externa del código:** hay un solo mantenedor.

## 4. Decisiones

**Decididas por el mantenedor:** A, B, C, D, E, F, G y H, y el límite de tráfico (§1). A, B, C, D, F y H se confirmaron el 2026-12-21, al lanzar la tarea 1; E y G, el mismo día. No hay decisiones pendientes.

**A. Avisos: pub/sub propio o caché de cliente de GLIDE: decidida por el mantenedor (2026-12-21).** Decisión: **pub/sub propio**.

| | Pub/sub propio | GLIDE `serverAssisted` |
|---|---|---|
| Modo `local` | Misma L1 (Caffeine) en los tres modos | No existe: haría falta Caffeine igualmente |
| Qué guarda en memoria | Objetos ya decodificados | Respuestas crudas: se decodifica en cada lectura |
| Cambios hechos fuera de la librería | No se detectan | Sí se detectan |
| Tráfico de avisos | Solo los de este `prefix` | Todas las escrituras del servidor; el filtro por prefijo sigue abierto ([PR 7636](https://github.com/valkey-io/valkey-glide/pull/7636)) |
| Corte de conexión | Dato viejo hasta `localTtl` | Vacía la caché desde 2.7.0 ([PR 7493](https://github.com/valkey-io/valkey-glide/pull/7493)) |
| Código nuestro | Tarea 5 | Menos código |

Se elegiría `serverAssisted` si importara más detectar cambios externos que la velocidad de lectura. Exige GLIDE 2.7.0 y RESP3.

**B. Clases Java corrientes en L2: decidida por el mantenedor (2026-12-21).** Decisión: **no en la primera versión**. En Java se usan clases generadas por `protoc`. Admitir cualquier POJO exigiría otra librería por reflexión (`protostuff-runtime`, última versión de 2022), con números de campo ligados al orden de declaración.

**C. Un solo módulo: decidida por el mantenedor (2026-12-21).** Decisión: **sí**. El coste: el JAR de GLIDE ocupa 44 MB y también lo arrastra quien solo use `local`. Si molesta, se separa después sin cambiar la API.

**D. Verificación de dependencias: decidida por el mantenedor (2026-12-21).** Decisión: conservar las sumas SHA-256 y quitar las firmas PGP, su llavero y sus scripts. La versión 0.1.0 se publica así, con las dependencias verificadas solo con SHA-256.

**E. Escritura en la fuente de la verdad: decidida por el mantenedor (2026-12-21).** `put` no escribe en la fuente. Quien define la escritura es el servicio, y después se invalidan L1 y L2 con aviso por pub/sub (decisión G).

**F. Modo `remote` con Valkey caído: decidida por el mantenedor (2026-12-21).** Decisión: **ir a la fuente sin guardar en memoria**, salvo que quien implementa fije `outageTtl`. Quien elige `remote` suele hacerlo para que todas las instancias vean lo mismo. El coste: durante la caída, la fuente recibe todas las lecturas; si es una API externa con límite de peticiones, conviene fijar `outageTtl`.

**G. Operación `write`: decidida por el mantenedor (2026-12-21).** La librería debe conocer las escrituras para invalidar antes de que venza el TTL. Su comportamiento está en §2.

**H. Claves compuestas: decidida por el mantenedor (2026-12-21).** Decisión: `String`, `Int`, `Long` y `UUID` se convierten solos; para cualquier otro tipo, quien crea la caché debe dar una función `key`.

```kotlin
caches.cache<UserKey, User>("users", key = { "${it.tenant}:${it.id}" }, source = { … }) { ttl = 10.minutes }
```

Sin esa función, la caché no se crea. No se usa `toString()` de una clase propia, porque puede cambiar al editarla o incluir datos personales, ni sus bytes protobuf, porque la codificación no está garantizada como estable. Dos claves distintas deben dar textos distintos.

## 5. Tareas

Una tarea = una rama desde `develop` y un PR. Las pruebas se escriben dentro de su tarea, antes del código; desaparecen la fase de pruebas en rojo, `verifyRedIsRed` y la trazabilidad. Está terminada cuando sus pruebas y `./gradlew build` pasan, el volcado ABI está al día y los commits llevan `Signed-off-by`. Si falta un dato, se corrige este archivo en el mismo PR.

Tamaño nominal: S = 0,5 días-persona, M = 1, L = 2,5.

| # | Tarea | Depende | Tamaño |
|---|---|---|---|
| 1 | Limpieza | — | M |
| 2 | API y modo `local` | 1 | M |
| 3 | Protobuf automático | 1 | S |
| 4 | Modo `remote` | 2, 3 | M |
| 5 | Modo `tiered` con pub/sub | 4 | L |
| 6 | Valkey caído | 5 | L |
| 6.1 | Prueba funcional con dos instancias | 6 | M |
| 7 | Fachada Java | 2, 3 | S |
| 8 | README y ejemplos | 6, 7 | S |
| 9 | Publicación 0.1.0 | 6.1, 8 | L |
| 9.1 | Límite de peticiones en vuelo de GLIDE | 9 | M |
| 9.2 | Correcciones antes de publicar 0.1.0 | 9.1 | M |
| 9.3 | Documentación del repositorio en inglés | 9.2 | M |

Se ejecutan en orden, de una en una. El detalle y los criterios de cada una están en §7.

Total nominal: 14 días-persona. Con el factor 1,7 del plan anterior, unos 24; aquel plan calculaba 72 y 122. La estimación no está contrastada con tareas ya hechas.

**Camino corto:** tras la tarea 2 ya hay una caché en memoria utilizable; tras la 6, los tres modos completos.

Las pruebas con Valkey real usan Docker y son dos tareas de Gradle aparte: `valkeyTest` (§7, tarea 4) y `functionalTest`, con dos instancias completas (§7, tarea 6.1). Sin Docker fallan, no se omiten. La versión 0.1.0 no se publica sin las dos en verde, ni antes de terminar las tareas 9.1 y 9.2. Las de tiempo usan `runTest` y un `Ticker` derivado de su planificador.

### 5.1 Datos ya medidos que ahorran trabajo

GLIDE 2.6.0 contra Valkey 9.2.1, medido el 2026-11-28:

- `SET NX PX` devuelve `OK` la primera vez y `null` la segunda. `GlideString` conserva los bytes exactos.
- `publish` recibe primero el mensaje y después el canal.
- Tras un corte, la suscripción se recupera sola y no repite mensajes.
- Por encima de `inflightRequestsLimit` (1 000 si no se fija), la orden falla con `RequestException` antes de enviarse (medido el 2026-12-23, solo y en cluster). Una petición ocupa su hueco hasta que se completa por respuesta o por `requestTimeout`; cancelar el `CompletableFuture` devuelto no lo libera.
- GLIDE 2.6.0 no conserva el orden de las llamadas, tampoco las hechas una tras otra desde un hilo (medido el 2026-12-23, Valkey 9.2.1): de 50 000 pares `SET` y `DEL` de una clave pedidos sin esperar, quedaron 729 claves.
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
| Reglas útiles | En `build-logic`: cabecera SPDX, higiene de datos personales, seguridad y matriz de *workflows* y bytecode de Java 11, con sus pruebas y su lista `allowed-doc-hosts.txt` |
| Decisiones | ADR 000, 004, 009, 010, 014, 031 y 032 |
| Utilidades de prueba | `assertThrowsSuspend`, `UserDto` |

### Se adapta

| Qué | Cambio | Tarea |
|---|---|---|
| `smart-cache-core` | Se renombra a `smart-cache`, el único módulo. La tarea 1 retira también los esqueletos de esta tabla: cada tarea los consulta con `git show 71f5797:<ruta>` y escribe la versión simple | 1 |
| Catálogo de versiones, `settings.gradle.kts`, `build.gradle.kts`, convención de Kotlin, `.gitignore` | Solo lo que usa un módulo; añadir Caffeine, protobuf y `.kotlin/` | 1 |
| `ci.yml` | JDK 11, 17 y 21; fuera los jobs `jackson3` y `verify`; ejecutar también al fusionar en `develop` | 1 |
| `verification-metadata.xml` y su script | Decisión D | 1 |
| `CONTRIBUTING.md`, `SECURITY.md`, `MAINTAINERS.md`, plantilla de PR, `feature_request.md`, `check-ci-governance.sh`, `check-oss-docs.sh` y su prueba, ADR 007 y 027 | Quitar referencias al proceso anterior | 1 |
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

**Defectos abiertos del plan anterior:** los nueve pendientes (003, 004, 012, 014, 015, 024, 026, 027 y los supuestos de 006) y las notas (a) a (e) del último estado se cierran sin decisión, porque desaparece lo que discutían. Solo dos dejan algo vigente: 006 queda resuelto en §2 y decisión H (`String`, `Int`, `Long` y `UUID` usan `toString()`; los demás tipos exigen `key`), y 012 en la tarea 7 (la fachada Java envuelve una caché ya creada).

## 7. Detalle de las tareas

Los títulos usan la palabra inglesa «Task» porque el orquestador la necesita para extraer cada apartado. **Antes de empezar cualquiera, leer §1 a §4 de `PLAN.md` y `CLAUDE.md`**: el contrato está allí y aquí no se repite.

### Task 1: Limpieza

**Objetivo:** dejar un único módulo que compila y sin restos del plan anterior. No implementa ninguna función de la caché.

**Pasos**
1. En §4, marcar A, B, C, D, F y H como decididas por el mantenedor, con la fecha del día.
2. Renombrar `smart-cache-core` a `smart-cache` con `git mv`. Quitar los demás módulos de `settings.gradle.kts` y del disco.
3. Borrar lo listado en §6, «Se elimina», y los esqueletos de «Se adapta». En el módulo quedan `SmartCacheException` y `LoadTimeoutException` como código, y `assertThrowsSuspend` y `UserDto` en `src/test`, con una prueba mínima de cada utilidad que quede.
4. Dependencias, en el catálogo: Caffeine 3.3.1, `kotlinx-serialization-protobuf` 1.11.0, `protobuf-java` 4.36.2, `kotlinx-coroutines-core-jvm` 1.11.0 y GLIDE 2.6.0, más las de pruebas. Caffeine, kotlinx y GLIDE van como `implementation`; `protobuf-java`, como `compileOnly` y `testImplementation`. El plugin de serialización de Kotlin se aplica solo para compilar pruebas.
5. Verificación de dependencias (decisión D), en la raíz y en `build-logic`: regenerar con `--write-verification-metadata sha256`, `verify-signatures` en `false`, sin claves ni llaveros. Adaptar `check-gradle-verification.sh`, su prueba y el ADR-027. Comprobar las sumas de las dependencias nuevas contra las que publica Maven Central.
6. Convención de Kotlin: quitar pruebas en rojo, `testFixtures`, `integrationTest` y `acceptanceTest`. `checkKotlinAbi` pasa a formar parte de `check`.
7. `build-logic`: conservar `AtOs02`, `AtOs08`, `AtOs09`, `AtOs10` y `AtM09`, adaptadas a un módulo, y borrar el resto con sus reglas.
8. CI: `build` con JDK 11, 17 y 21; pruebas de `build-logic` y scripts dentro del job `ci`; ejecución en PR y en `push` a `develop`. Se mantienen `codeql` y `dependency-review`, las acciones fijadas por SHA y los permisos mínimos.
9. Documentos: actualizar los de «Se adapta». La plantilla de PR refleja los criterios de §5. `SECURITY.md` apunta a §3.4. Añadir `.kotlin/` a `.gitignore`. Quitar la nota inicial de `PLAN.md` sobre controles en rojo.

**Terminada cuando**
- `./gradlew clean build`, `./gradlew -p build-logic cleanTest test`, `scripts/check-*.sh` y `scripts/test/*.sh` pasan.
- `./gradlew projects` muestra un solo módulo y no existe ningún archivo de «Se elimina».
- `git grep -nE 'TODO\("T-|PLAN-DEFECT|ACCEPTANCE-TESTS|verifyRedIsRed'` solo devuelve líneas de `PLAN.md`, `CLAUDE.md` o los ADR.

**No tocar:** `.claude/`, los archivos ignorados por git y el historial.

### Task 2: API y modo `local`

**Objetivo:** una caché en memoria utilizable, con el contrato definitivo.

**Archivos:** `SmartCaches.kt`, `SmartCache.kt`, `CacheOptionsBuilder.kt` (`CacheOptions.kt` queda para la clase Java de la tarea 7) y, en `internal/`, `LocalCache.kt` (Caffeine), `SingleFlight.kt`, `Marks.kt`, `CacheRuntime.kt` (reloj, *dispatcher*, *executor* y puntos de control de pruebas) y `DefaultSmartCache.kt`. Se pueden unir si quedan pequeños.

**Detalle**
- Firmas de §2.2, sin `remote`, `tiered` ni `asAsync`. La función `inline` llama a otra `@PublishedApi internal` que recibe los `KType`.
- Caffeine con expiración variable por entrada (`expireVariably`): las tareas 5 y 6 guardan con vencimientos distintos. El `Ticker`, el *dispatcher* y los puntos de control de las pruebas entran por un constructor `internal`.
- La carga corre en un *scope* propio con `SupervisorJob`, que `close()` cancela.
- `loadTimeout` se convierte en `LoadTimeoutException` antes de llegar a quien espera: `TimeoutCancellationException` parecería una cancelación suya.
- `write` invalida dentro de `NonCancellable`. Si la escritura falla y la invalidación también, el segundo error se añade con `addSuppressed`.
- `localTtl` y `outageTtl` se rechazan en `local`.
- `SmartCacheException` no tiene hoy un constructor de un argumento que Java pueda usar (falta `@JvmOverloads`). Se corrige al reducir la API a §2.2; la tarea 7 lo comprueba desde Java.

**Pruebas**
- Un `get` sin dato consulta la fuente y el siguiente no. 1 000 lecturas simultáneas de una clave hacen una sola carga.
- `null` y excepción de la fuente no se guardan, y el siguiente `get` vuelve a consultarla.
- Vence `loadTimeout`: todos reciben `LoadTimeoutException` y la clave queda libre.
- Cancelar a uno de los que esperan no afecta al resto ni a la carga.
- Expira al cumplirse `ttl` y no antes. Se respeta `maxEntries`.
- Un `invalidate` durante la carga impide guardar. Una lectura posterior al `invalidate` no se une a la carga anterior.
- `write` ejecuta la escritura una vez, devuelve su resultado e invalida todas sus claves si termina bien, falla o se cancela. Conserva el error original.
- `put` durante una carga gana a la carga.
- Claves: los cuatro tipos directos, una compuesta con `key`, y rechazo sin ella.
- Se rechazan opciones, nombres y nombres repetidos inválidos. `close()` repetido y uso posterior.

**Terminada cuando** pasan las pruebas y `./gradlew build`, y el volcado ABI coincide con §2.2.

### Task 3: Protobuf automático

**Objetivo:** convertir valores a bytes y al revés sin que el usuario escriba un códec (§2.1).

**Archivos:** `internal/ValueCodec.kt`.

**Detalle**
- Una función `internal` recibe el `KType` y devuelve el códec, o lanza `IllegalArgumentException` con las dos opciones válidas y el nombre del tipo.
- Orden: `String` y `ByteArray`; clase de `protoc` (`MessageLite`, con el *parser* de `getDefaultInstance`); serializador de kotlinx.
- `protobuf-java` puede no estar en la aplicación: se detecta sin provocar `NoClassDefFoundError`.
- Todavía no se conecta a ninguna caché: lo hace la tarea 4. `local` nunca lo usa.

**Pruebas**
- Ida y vuelta de cada tipo de la tabla de §2.1, de `List<User>` y de una clase con propiedad nulable. Como clase de `protoc` sirve `Timestamp`, incluida en `protobuf-java`.
- Un campo nuevo con valor por defecto se lee en ambos sentidos.
- Se rechaza un tipo no admitido. Bytes ilegibles producen un error que no contiene los bytes.
- Funciona sin `protobuf-java` en el *classpath*.

**Terminada cuando** pasan las pruebas y `./gradlew build`.

### Task 4: Modo `remote`

**Objetivo:** guardar en Valkey, sin memoria local.

**Archivos:** `ValkeyConfig.kt` y, en `internal/`, `L2Store.kt` (puerto), `GlideL2Store.kt` (único archivo que usa GLIDE hasta la tarea 5), `RemoteSmartCache.kt` (la caché de `remote`; la tarea 5 la une con `DefaultSmartCache` o la reutiliza) y `ManagedCache.kt` (lo que `SmartCaches` pide a cada caché). En pruebas, un `L2Store` en memoria con fallos programables y, en `src/valkeyTest`, el ayudante de Docker (`Docker.kt`).

**Detalle**
- Puerto: leer, escribir con TTL y con o sin `NX`, borrar y cerrar. Todo `suspend`.
- *Standalone* y cluster según `cluster`. TLS activo salvo `withTls(false)`. El cliente se crea al llamar a `remote`.
- Si Valkey no responde, al arrancar o en una operación: §3.2 (tarea 6). Si rechaza una orden: §3.1.
- Un tipo no admitido por §2.1 se rechaza al crear la caché.
- El códec de valores se construye una vez por caché, al crearla, no en cada operación.
- Los `ByteArray` no se copian: la KDoc documenta que no deben modificarse después de `put` ni tras leerlos.
- `valkeyTest`: tarea de Gradle con su propio *source set*, fuera de `check`. Usa Docker con la imagen oficial `valkey/valkey` 9.2.1, fijada por *digest*, y llama a la orden `docker` desde un ayudante de pruebas, sin dependencias nuevas.
- El ayudante arranca un servidor solo o un cluster de tres primarios, y sabe pararlo y volver a arrancarlo con los mismos datos (`appendonly yes`), en el mismo puerto o en otro libre. Publica solo en puertos libres de `127.0.0.1`. El cluster va en un único contenedor, con los mismos puertos dentro y fuera, para que las direcciones que anuncian los nodos sirvan desde la máquina.
- Los contenedores llevan una etiqueta propia de la ejecución y se borran siempre, también si la prueba falla. No se toca ningún otro contenedor, imagen ni volumen.
- CI: job `valkey` con JDK 21, que ejecuta `valkeyTest` con el Docker del *runner*. Se añade a `needs` del job `ci`.
- En `ci.yml`, el job `ci` ejecutaba `./gradlew classes` antes de las pruebas de `build-logic` porque AT-M09 lee el bytecode compilado: una dependencia de orden que no se veía. Hecho: se quitó ese paso y la tarea `test` de `build-logic` compila el módulo antes (`compileModuleForBytecodeTest`).
- `ValkeyConfig` solo expone `host`, los `with...` y `toString()`; sus campos son `internal`. No se puede fijar un usuario sin contraseña. `remote` espera hasta 30 s a conectar (un cliente que conecta después se cierra) y, si lanza, `SmartCacheException` lleva el nombre de la clase del error de GLIDE, nunca su mensaje. `outageTtl` se valida (> 0 y ≤ `ttl`). Una contraseña errónea lanza al arrancar (§2, "Arranque").

**Pruebas**
- Con dobles: carga una vez y la segunda lectura sale de L2; `NX` que encuentra otro valor devuelve lo cargado y no lo pisa; bytes ilegibles se recargan y se sobrescriben; un valor que no se puede codificar se devuelve sin guardarse; formato exacto de la clave en Valkey.
- Con Valkey real, solo y en cluster: escribir, leer, `NX`, vencimiento y borrado. Dos instancias comparten el dato.
- `toString()` de `ValkeyConfig`, los logs y las excepciones no muestran la contraseña, tampoco con una errónea.
- Crear una caché `local` no carga la clase `BaseClient`.

**Terminada cuando** pasan `./gradlew build` y `./gradlew valkeyTest`.

### Task 5: Modo `tiered` con pub/sub

**Objetivo:** L1 y L2 juntos, con aviso a las demás instancias.

**Archivos:** en `internal/`, `InvalidationBus.kt` (puerto), `GlideInvalidationBus.kt` e `InvalidationMessage.kt`. En pruebas, un bus en memoria que permite perder, retrasar y duplicar mensajes.

**Detalle**
- Canal y mensaje de §3. Al leerlo se separa en tres partes como máximo: la clave puede contener saltos de línea.
- `originId` es un UUID por cada `SmartCaches`. Un solo canal para todas sus cachés.
- Se usa *callback*, nunca *polling*. Comprobar en GLIDE 2.6.0 si un mismo cliente puede suscribirse y enviar comandos; si no, dos clientes. Hecho: con RESP3 un solo cliente hace las dos cosas (lo prueba `GlideInvalidationBusTest`, solo y en cluster), y `tiered` usa uno por instancia.
- `tiered` no termina de arrancar hasta tener la suscripción activa.
- Se avisa después de escribir o borrar en L2. Un fallo al avisar se registra y no hace fallar la operación.
- L1 guarda con `localTtl`.
- Con bytes ilegibles en L2, una carga hace `SET` sin `NX` y puede pisar un `put`. Pasa con un `put` de otra instancia B (las marcas no se comparten y en `remote` no hay avisos) y también con uno de la misma instancia: el `put` incrementa la marca antes de su `SET`, pero una carga que ya comprobó su marca y aún no ha enviado su `SET` (entre la comprobación y el envío) lo sobrescribe después del `put`. Lo fija una prueba de regresión con un punto de control antes del `SET` de la carga, en `remote` y en `tiered` (en `tiered`, L1 no guarda ese valor porque la marca cambió). GLIDE 2.6.0 admite `SET … IFEQ` con su API tipada (`conditionalSetOnlyIfEqualTo`), pero exige Valkey ≥ 8.1 y no se adopta. Decidido por Edgar: la ventana se acepta y §3.3 la acota.
- `loadTimeout` mide solo la fuente. Antes y después de ella, una carga solo está acotada por el `requestTimeout` de GLIDE. El `GET` a L2 en `tiered` debe conservar ese límite: ninguna llamada a L2 sin límite, y `requestTimeout` no se sustituye.
- En `SmartCaches.remote`, si construir `SmartCaches` o su *runtime* falla después de que `connect` tenga éxito, el cliente no se cierra. Cerrar el almacén en ese camino al tocar ese constructor. Hecho, en `remote` y en `tiered`.

**Pruebas**
- Con dobles: un `write` o `invalidate` en A borra L2 y la L1 de A y de B, y el siguiente `get` en B consulta la fuente. `put` en A hace que B lea el valor nuevo.
- Se ignora un aviso propio, mal formado o de una caché desconocida. Uno duplicado no hace daño.
- Un aviso durante la carga impide guardar en L1, forzado con un punto de control en cada paso de §3.
- Un aviso perdido deja el dato viejo como máximo `localTtl`.
- Dos `put` simultáneos no dejan en L1 un valor distinto del de L2.
- Con Valkey real, solo y en cluster: dos instancias; y siguen recibiendo avisos después de `CLIENT KILL TYPE pubsub`.

**Terminada cuando** pasan `./gradlew build` y `./gradlew valkeyTest`.

### Task 6: Valkey caído

**Objetivo:** el comportamiento de §3.2, en `tiered` y `remote`. Sustituye al provisional de la tarea 4.

**Archivos:** en `internal/`, `OutageMode.kt` (estado, claves pendientes y recuperación) y su uso en `RemoteSmartCache.kt` y `SmartCaches.kt`, que sirven a `remote` y `tiered` desde las tareas 4 y 5. `GlideErrors.kt` clasifica los errores de GLIDE y hace la prueba TCP de las semillas.

**Detalle**
- Un estado por cada `SmartCaches`, compartido por sus cachés. Las pendientes son un conjunto de (caché, clave).
- Entran en modo caído los errores de conexión y los vencimientos. Un error de datos o de permisos no: se registra y se trata como fallo de esa operación.
- Anotar una pendiente y pasar a modo normal usan el mismo cerrojo. No se llama a Valkey ni a la fuente con el cerrojo tomado.
- Un `put`, `invalidate` o `write` cuya orden a L2 vence queda pendiente: pudo aplicarse o no.
- Arranque con Valkey parado: se entra en modo caído y se sigue intentando conectar. Una contraseña o configuración errónea lanza. Comprobar que GLIDE los distingue; si no, parar y consultar a Edgar.
- Un único aviso en el log al entrar y otro al salir.
- `L2StoreException` guarda solo el nombre de la clase: hay que distinguir errores de conexión o vencimiento de errores de datos o permisos con un campo que se rellene al traducir los errores de GLIDE, no comparando nombres.
- El puerto `L2Store` no tiene una prueba de conexión para el chequeo cada 5 s: añadirla.
- `GlideL2Store` relanza cualquier `CancellationException`, también la de un `CompletableFuture` cancelado por otro. Debe relanzarla solo si la corrutina está cancelada; si no, traducirla a `L2StoreException`.
- El modo caído depende de que `requestTimeout` sea finito, para que ninguna operación espere a Valkey sin límite: mantenerlo validado > 0 y nunca sin límite.
- Todo incremento de `marks`, también el de la recuperación, se hace bajo el cerrojo de su marca. En la recuperación: incrementar todos los `marks`, cada uno bajo el cerrojo de su marca, y después vaciar la memoria. Al revés, una carga de la caída que compruebe su marca aún sin cambiar guarda entre el vaciado y el incremento, y su valor sobrevive.
- Regla de la tarea 5: en `tiered` y en modo normal, L1 guarda un valor cargado solo si L2 lo tiene (no si Valkey rechaza el `SET` ni si `NX` encuentra otro valor). No vale en modo caído: §3.2 guarda en L1 con `outageTtl`.
- Los puntos de control no significan lo mismo en cada modo: `beforeStore` va antes del `SET` en L2 en `remote` y `tiered` (en `local`, antes de guardar en L1); `afterStore` va tras el `SET` en `remote` y tras guardar en L1 en `tiered`, donde no se ejecuta si el `SET` no escribió. Las pruebas que fuercen un paso usan un punto con el mismo sentido en ambos modos (por ejemplo, uno propio para el `SET` en L2).

**Pruebas**
- Con dobles y tiempo virtual: `tiered` lee y escribe en memoria, y vence en `outageTtl`. Lo que ya estaba en L1 conserva `localTtl`.
- En modo caído no se llama a Valkey salvo la prueba cada 5 s.
- Al volver: se borran las pendientes de L2, se avisa y se vacía L1, en ese orden. El siguiente `get` consulta la fuente.
- Una carga iniciada durante la caída no guarda nada después. Un `write` en cada paso de la recuperación no pierde su clave.
- Si falla la recuperación, sigue caído y conserva las pendientes. Al pasar de 100 000, avisa en el log y no crece.
- `remote` sin `outageTtl` va siempre a la fuente con carga única; con él, se comporta como `tiered`.
- Con Valkey real: parar y arrancar el servidor con dos instancias, y arrancar la aplicación con el servidor parado.

**Terminada cuando** pasan `./gradlew build` y `./gradlew valkeyTest`, y no queda ninguna mención al comportamiento provisional.

### Task 6.1: Prueba funcional con dos instancias

**Objetivo:** comprobar la librería como la usaría un servicio: dos procesos, Valkey real y una API externa. Es requisito para publicar 0.1.0.

**Archivos:** *source set* `functionalTest` con su tarea de Gradle, fuera de `check`. Reutiliza el ayudante de Docker de la tarea 4 (`src/valkeyTest/.../Docker.kt`: `StandaloneValkey.restart(onPort)`, `Docker.freePort()` y `awaitCondition`); `functionalTest` debe poder verlo, asociando su compilación a la de `valkeyTest` o moviendo el ayudante a un *source set* compartido. No cambia el código de la librería: si aparece un fallo, se escribe la prueba que lo reproduce y se corrige en esta misma rama.

**Detalle**
- **API falsa:** un `HttpServer` del JDK dentro de la prueba, con un valor por clave. Admite GET y POST, cuenta las lecturas por clave y puede retrasar respuestas.
- **Instancia:** una aplicación mínima en modo `tiered`, con `get` y `write` contra la API falsa. La prueba arranca dos procesos de Java, A y B, y les habla por HTTP en `127.0.0.1`. Son procesos separados para poder matar uno de verdad.
- **Tiempos:** `localTtl` y `outageTtl` se eligen por escenario. Donde se comprueba un aviso o la recuperación son mucho más largos que la espera máxima, para que el vencimiento no oculte un fallo. Por eso cada instancia tiene dos cachés: una con memoria de 3 s (el vencimiento del escenario 4) y otra de 20 min (todo lo demás). Los escenarios 4 y 5 son una sola prueba, porque el 5 continúa la caída del 4.
- **Esperas:** se consulta una condición hasta un plazo máximo, con mensaje de error claro. Sin pausas fijas y sin repetir la prueba hasta que pase.
- Cada escenario usa claves nuevas. Los procesos y contenedores se cierran siempre.
- CI: se ejecuta en el job `valkey`, después de `valkeyTest`.

**Pruebas**
1. **Lectura fría y caliente:** la primera lectura en A consulta la API una vez. La segunda en A y la primera en B no la consultan.
2. **Escribir en una y leer en la otra:** con el dato en la L1 de ambas, un `write` en A hace que B devuelva el valor nuevo por el aviso, antes de `localTtl`.
3. **Ráfaga sobre una clave:** 200 lecturas simultáneas de un dato ausente, repartidas entre A y B, con la API retrasada. Todas reciben el valor y la API recibe como máximo una lectura por instancia.
4. **Valkey apagado:** A y B siguen respondiendo. Un `write` en A llega a la API y A devuelve el valor nuevo. B puede conservar el viejo hasta que venza su memoria, y después lee el nuevo de la API.
5. **Valkey recuperado:** antes de que A pueda reconectarse, la prueba arranca Valkey con los datos de antes de la caída en otro puerto libre, que A y B no usan, confirma que el valor viejo de la clave escrita en el escenario 4 seguía guardado y lo para; sin eso no probaría nada. Así la lectura no compite con la recuperación de A, que borra sus pendientes. Solo entonces Valkey vuelve, con esos datos, en el puerto de A y B. La prueba no lee en B hasta comprobar que la clave ya no está en L2, es decir, hasta que A se ha recuperado y ha ejecutado su `DEL`: si B se recuperara primero y perdiera el aviso de A mientras se resuscribe, leería el valor viejo de L2 y lo conservaría durante `localTtl`. Después, A y B devuelven el nuevo, y un `write` posterior en B vuelve a avisar a A.
6. **Reinicio de una instancia:** con Valkey en marcha se mata A sin cerrarla. B sigue funcionando. A arranca de nuevo, lee de L2 sin consultar la API y recibe los avisos de B.

**Fuera de esta prueba:** carga, rendimiento y cluster, que ya cubre `valkeyTest`. Tampoco se comprueba matar una instancia durante la caída: perder sus claves pendientes es un límite aceptado (§3.2).

**Terminada cuando** pasan `./gradlew build`, `./gradlew valkeyTest` y `./gradlew functionalTest`, también en CI.

### Task 7: Fachada Java

**Objetivo:** usar todo desde Java sin tipos de Kotlin.

**Archivos:** `SmartCachesAsync.kt`, `SmartCacheAsync.kt` y `CacheOptions.kt`, en el mismo paquete que el resto y con las firmas de §2.2.

**Detalle**
- Envuelve `SmartCaches` y no repite lógica. Los `Class<K>` y `Class<V>` se convierten en `KType`.
- El error llega como causa de `CompletionException`, sin `CancellationException` inventadas.
- Los `Duration` de Kotlin y los constructores que Java no puede usar quedan ocultos con `@JvmSynthetic`.
- Las pruebas con JDK 11 y 17 no se han ejecutado nunca en local (la tarea 1 solo pudo probar el 21): se confirman en CI.
- Se comprueba desde Java que `SmartCacheException` se puede construir con un solo argumento (ver la tarea 2).

**Pruebas** (escritas en Java, en `src/test/java`)
- Los ejemplos Java de §2, en los tres modos con dobles.
- La excepción de la fuente llega como causa. Una fuente que lanza antes de devolver el `CompletionStage` se trata igual.
- Cancelar el futuro de un `get` no cancela la carga compartida. Cancelar un `write` invalida igualmente. Cancelar el futuro de `invalidate` o `put` nada más recibirlo no impide la orden, en los tres modos y en modo caído.
- Clase generada por `protoc` en `remote`. Un POJO se rechaza en `remote` y se acepta en `local`.

**Terminada cuando** pasan `./gradlew build` y las pruebas con JDK 11, 17 y 21.

### Task 8: README y ejemplos

**Objetivo:** que alguien empiece en cinco minutos.

**Detalle**
- README en inglés: qué es, instalación, un ejemplo por modo en Kotlin y en Java, `write` frente a `invalidate`, qué ocurre con Valkey caído, garantías de §3.3 y riesgos de §3.4 en lenguaje claro, y cómo evolucionar una clase guardada.
- Comparación breve con JetCache, Redisson y la caché de cliente de GLIDE. Cada dato se comprueba en su documentación oficial ese día y la enlaza. Los dominios nuevos se añaden a `allowed-doc-hosts.txt`.
- Los ejemplos viven en `src/test` como pruebas; una comprobación asegura que el texto del README coincide con ellos.
- Decir que `kotlinx-serialization-protobuf` es experimental según su documentación.
- Explicar en el README que renombrar una subclase de una clase `sealed`, o reordenar campos sin `@ProtoNumber`, cambia el formato guardado.
- Avisar de que las cargas corren por defecto en `Dispatchers.Default`: una fuente que bloquea (JDBC, un cliente HTTP bloqueante) ocupa sus hilos. Hay que envolverla en `withContext(Dispatchers.IO)` o usar un cliente no bloqueante. `loadTimeout` libera la clave igualmente, porque su temporizador corre en un hilo propio.
- Decir que el *logger* nativo de GLIDE escribe por la salida estándar y puede mostrar direcciones, y que quien usa la librería lo configura con `glide.api.logging.Logger`: la librería no lo cambia. La comprobación de que no se filtra la contraseña cubre el nivel de log por defecto de GLIDE; quien active su log de depuración o traza lo hace bajo su responsabilidad.
- Avisar de que `withTls(false)` con contraseña envía la contraseña en claro.
- Con un primario de cluster caído, la instancia puede alternar entre modo normal y caído cada 5 s: vacía L1 en cada vuelta y escribe dos líneas de log por vuelta (§3.2).
- Durante el reinicio normal de un cluster arrancado caído puede salir una vez el `WARNING` de «no es una caída, revisa credenciales y configuración», si una semilla acepta TCP antes de que el cluster esté listo. La instancia sigue reintentando.
- Los permisos ACL que pide §2.
- Sección Java del README:
  - Desde Java, `source` y el bloque de `write` corren en hilos de la librería (`Dispatchers.Default`) y no deben bloquear; el trabajo bloqueante va en un *executor* propio.
  - Con `-ea`, el error puede llegar como una copia de la misma clase cuya causa es la original: comparar por tipo o recorrer las causas.
  - Cancelar el futuro de `write`/`writeAll` lo cancela en el acto para quien llama, pero la invalidación ocurre cuando termina la etapa del consumidor; si esa etapa no termina nunca, no se invalida. `close()` con una etapa pendiente puede no enviar el `DEL` (L2 conserva el valor hasta `ttl`).
- Corregir la KDoc de `maxEntries` en `CacheOptionsBuilder.kt` («`remote` keeps no entries in memory» ya no es cierto con `outageTtl`) y el comentario de `GlideErrors.kt` que cita el informe de la tarea 6, que no está versionado.

**Terminada cuando** los ejemplos se ejecutan en `./gradlew build` y pasan `check-oss-docs.sh` y las pruebas de `build-logic`.

### Task 9: Publicación 0.1.0

**Objetivo:** dejar lista la versión. **Publicar, hacer público el repositorio y crear la etiqueta los hace Edgar**, después de la tarea 9.1.

**Decidido por Edgar**
- Se publica desde la máquina de Edgar. No hay atestación de procedencia del build: `SECURITY.md` no la promete y la verificación es la firma GPG.
- `maven-publish` y `signing` de Gradle, y subida del *bundle* desde la web de Central Portal. Sin *plugins* de la comunidad ni dependencias nuevas.
- Coordenadas: `io.github.edgar2701:smart-cache:0.1.0`. El paquete del código sigue siendo `io.github.edgar2701.smartcache`.
- 0.1.0 sale con las dependencias verificadas solo con SHA-256 (decisión D), sin Dokka, sin SBOM y con las versiones actuales de las dependencias.
- La identidad de la clave que firma GLIDE 2.6.0, sin fuente oficial, se acepta también para 0.1.0. Se pedirá a sus mantenedores que publiquen la huella (ADR-032); 0.1.0 no espera a la respuesta.

**Preparación por el agente, en la rama**
- Al fijar `group` y versión, `README.md` (coordenadas y estado) y `ReadmeTest` quedan coherentes. Hoy, cambiar solo `smartcache.group` deja `:smart-cache:test` en `UP-TO-DATE`: los valores de `gradle.properties` deben ser entrada de la tarea `test`.
- `maven-publish` y `signing` con las credenciales fuera del repositorio. POM con licencia, SCM y desarrollador con dirección *noreply*. JAR de fuentes y de documentación (este, sin documentación generada: un `README.txt` que remite a las fuentes, porque Dokka sería una dependencia nueva).
- El *bundle* se construye con `releaseBundle`, con `gpg` y `gpg-agent`; el único repositorio de publicación es un directorio bajo `build/`. Su prueba es `scripts/test/test-release-bundle.sh`; la del proyecto externo, `release/consumer-check/run.sh`. Antes de subir y después de publicar, `release/verify-signatures.sh` comprueba que firma la clave de `SECURITY.md` (prueba: `scripts/test/test-verify-signatures.sh`). Los pasos de Edgar están en `docs/publicacion.md`.
- Revisar las versiones de GLIDE, Kotlin y kotlinx, y proponer cambios si hay arreglos relevantes.
- Revisar también la versión del plugin de Kover: el actual provoca el aviso de Gradle `Configuration.setVisible(boolean)`, que se elimina en Gradle 11. Buscar una versión que lo arregle.
- Contrastar la identidad de los firmantes de las dependencias de ejecución, que el ADR-032 dejó sin contrastar; el resultado se anota en él.
- Publicar en un repositorio local y usarlo desde un proyecto externo limpio, en Kotlin y en Java, en los tres modos.
- `CHANGELOG.md` y una lista de pasos manuales para Edgar: repositorio público, protección de `main` y comprobaciones pendientes del ADR-031, claves, publicación y etiqueta. Las comprobaciones manuales de `docs/publicacion.md` sustituyen a `scripts/verify-repo-protection.sh`, que no existe.

**Terminada cuando** `valkeyTest` y `functionalTest` pasan en el commit que se va a publicar, el proyecto externo funciona con la versión local y Edgar tiene la lista. Después de publicar, se repite con la versión de Maven Central.

### Task 9.1: Límite de peticiones en vuelo de GLIDE

**Objetivo:** que §3.1 se cumpla también bajo carga. Es requisito para publicar 0.1.0. Va en su propia rama, después de fusionar la tarea 9.

**El fallo** (medido con GLIDE 2.6.0 y Valkey 9.2.1, en `remote`): por encima de su límite de peticiones en vuelo, GLIDE rechaza las nuevas con `RequestException`, que hoy se trata como una orden rechazada por Valkey. Con Valkey colgado y 2 000 lecturas a la vez, un `write` lanzó `SmartCacheException`, la clave no quedó pendiente y L2 conservó el valor viejo. Con Valkey sano, de 3 000 `invalidate` a la vez fallaron 179, y de 6 000, 496; con 500 y 1 500, ninguno. Cada carga rechazada escribe hasta dos líneas de log.

**Archivos:** en `internal/`, `GlideL2Store.kt` y `DefaultSmartCache.kt`; además, `SmartCache.kt`.

**Detalle**
- Limitar en `GlideConnection.call` las peticiones simultáneas por debajo del límite de GLIDE, que se fija de forma explícita. Tras esperar turno, volver a mirar el modo caído, para que las operaciones en cola no esperen cada una un vencimiento. Subir solo el límite no basta: mueve el umbral.
- Si aun así se rechaza un borrado, la clave queda pendiente. GLIDE usa el mismo tipo de error que para un rechazo por permisos y el mensaje no se lee: si cumplirlo obliga a cambiar §3.1, §3.2 o §3.3, preguntar a Edgar antes.
- `ttl = Duration.INFINITE` se rechaza al crear la caché con `IllegalArgumentException`: hoy se acepta y no puede funcionar en L2 (razonado, no medido).
- La KDoc de `write`, `invalidate` y `put` dice que lanzan `SmartCacheException` cuando Valkey rechaza la orden y, en `write`, que el bloque ya se ha ejecutado.
- Hecho: el límite está descrito en §3.2. Medido con Valkey colgado y `requestTimeout` de 1 s, solo y en cluster: 2 000 lecturas, un `write` entre ellas o 6 000 `invalidate` terminan en algo más de 1 s, con una sola línea de log al entrar en modo caído.

- **Pendiente, sin resolver:** en la primera ejecución de `valkeyTest` de esta tarea, el cluster de `ReadmeAclTest` no quedó sano en 90 s (nodo del puerto 38133); la siguiente pasó. No se guardaron los otros puertos ni los logs de los nodos. Dos puertos separados 10 000 (uno es el puerto de bus del otro) reproducen el síntoma, y la ayuda de las pruebas ya no los elige, pero es una causa posible demostrada, no la causa probada de aquel fallo. 60 arranques con puertos al azar no lo repitieron. Si reaparece, el mensaje de la prueba trae los puertos y los logs de los nodos.
- **Menores abiertos:**
  - Posible mejora después de 0.1.0, sin cambio de API: un `DEL` que espera comparte el envío de otro `DEL` de la misma clave que ya esté esperando.
  - La cola de espera no tiene límite de tamaño.
  - La marca de una carga no se vuelve a leer tras esperar turno, y su `SET NX` no se retiene por clave (lo cubre §3.3).

**Pruebas**
- `valkeyTest`, en `remote` y `tiered`, con Valkey sano: una orden cancelada mientras espera turno llega a Valkey, y `close()` envía las que están en cola; con Valkey colgado, `close()` termina y avisa una vez.
- `valkeyTest`, en `remote` y `tiered`, con Valkey colgado bajo carga: un `write` en medio de 2 000 lecturas termina sin error y, al recuperarse, L2 no conserva el valor viejo.
- `valkeyTest`, en `remote` y `tiered`, con Valkey sano: en una ráfaga de 6 000 `invalidate` no falla ninguno.
- Se rechaza `ttl = Duration.INFINITE`.

**Terminada cuando** pasan `./gradlew build`, `./gradlew valkeyTest` y `./gradlew functionalTest`. La versión que se publica es un commit que ya la incluye.

### Task 9.2: Correcciones antes de publicar 0.1.0

**Objetivo:** corregir lo que salió al integrar la librería en otro proyecto y los menores de las revisiones que afectan a quien la usa. Es requisito para publicar 0.1.0. El *bundle* ya validado en Central se descarta (*Drop*) y se repite `docs/publicacion.md` desde el paso 7.

**Ampliación de Edgar (antes de publicar):** A) sección del README sobre llamadas desde código bloqueante (punto 5) y ejemplo de `write` que captura la excepción (punto 7); B) lista *Before production* y cómo probar una caché `tiered`, con un ejemplo verificado; C) README reordenado, con inicio rápido primero y clústeres, permisos y comparativa en `docs/cluster.md`, `docs/permissions.md` y `docs/comparison.md`, con `ReadmeTest` sobre todas; D) `InvalidationFailedException`, sin `result`.

**Resultado.** Los puntos 1 a 4 se reprodujeron y están corregidos; A a D, hechos. Del punto 1, la causa era la hipótesis: al soltar el cliente, GLIDE vacía las suscripciones actuales, conserva la deseada e intenta resuscribir. Sin el permiso `UNSUBSCRIBE` queda una línea `ERROR` por cierre (documentado).

**Ronda 2 (Edgar):** corregido el arranque *standalone* con `requestTimeout` ≥ 3 s y Valkey rechazando la conexión, que lanzaba en vez de arrancar en modo caído (§2); `UNSUBSCRIBE` pasa a estar en el `ACL SETUSER` de ejemplo; los ejemplos de `write` solo capturan la excepción si su bloque terminó; y un `write` de Java cuyo *future* ya se completó (`orTimeout`) registra los borrados rechazados.

**Encontrado al hacerla, sin corregir:**
- Quien espera con `runBlocking` en todos los hilos de `Dispatchers.Default` deja las cargas sin arrancar, y `loadTimeout` no salta: la llamada no termina. El README lo advierte.

**Revisores:** el de la tarea, `cache-consistency-reviewer`, `ecc:silent-failure-hunter` y `ecc:security-reviewer`.

**Código.** Cada punto se reproduce primero con una prueba que falla; si no se reproduce, se anota aquí y no se cambia nada.

1. **`ERROR` de GLIDE en cada cierre de `tiered`**, con Valkey sano: `Failed to subscribe Exact channels: Internal client has been dropped`, en la salida estándar. Se reproduce con `SmartCaches.tiered(config, prefix).use { Thread.sleep(1000) }`. Causa sin investigar; hipótesis: `GlideConnection.close()` cierra el cliente con la suscripción activa. Si no se puede evitar sin cambiar el registro de GLIDE de la aplicación, se documenta en el README.
2. **`ValkeyConfig.withRequestTimeout` con una duración negativa enorme** lanza `ArithmeticException` en vez de `IllegalArgumentException`: `requestTimeoutMillis` se calcula antes del `require`.
3. **Getters `internal` de `ValkeyConfig`, contraseña incluida**, visibles desde Java con su nombre alterado. Ocultarlos con `@get:JvmSynthetic`, sin cambiar la API pública, y probarlo desde Java.
4. **Fallos sin registro en un *future* cancelado** (`internal/OutageMode.kt`): una orden de `invalidate` o `put` que termina de inmediato con un `Error` de la JVM no deja log, y tampoco la cancelación que llega entre la comprobación y la entrega del resultado. No se conoce un caso real con GLIDE.

**Documentación** (en inglés, en `README.md`)

5. Quien llama no debe esperar bloqueado (`runBlocking`, `join()`) en los hilos que usa la fuente: con 100 llamadas en `Dispatchers.IO`, 64 fallaron con `LoadTimeoutException`; desde Java, igual con el *executor* de la fuente. Dar a la fuente sus propios hilos (`Dispatchers.IO.limitedParallelism(n)` o un *executor* propio).
6. Cómo llevar los avisos a SLF4J: `org.slf4j:slf4j-jdk-platform-logging`, dependencia de quien usa la librería, no de ella.
7. Ejemplo de `write` cuando Valkey rechaza el borrado: guardar el resultado dentro del bloque, porque `write` lanza aunque el bloque haya terminado.
8. Siempre se usa la base de datos 0 de Valkey.
9. En Kotlin, el bloque de `write` corre en la corrutina de quien llama.
10. En los ejemplos con usuario ACL, `System.getenv("VALKEY_PASSWORD")` sin definir da un `NullPointerException` poco claro: mostrar el error de configuración de forma explícita.

**Publicación**

- Si se publica otro día, cambiar la fecha de 0.1.0 en `CHANGELOG.md`, y anotar en él lo que cambie para quien usa la librería.
- La etiqueta `v0.1.0` va sobre el commit de `main` desde el que se construya el *bundle* nuevo.

**Ronda 3 (Edgar: los menores conocidos entran en 0.1.0):** `TwoInstancesExample` falla con `IllegalStateException`, también dentro de un `launch`, y carga en las dos instancias; los ejemplos de `write` registran la excepción; `close()` deja una línea `DEBUG` si no se confirma la retirada; un aviso perdido después de `close()` se registra; la KDoc de `ValkeyConfig` dice que no se serialice; el job `valkey` del CI ejecuta el proyecto externo con Kotlin 2.2 (2.2.0 pasa y 2.1.0 no compila, medido); el README dice qué opciones rechaza cada modo. No cambia qué opciones acepta cada modo, y siguen sin decidir el límite de la cola de espera y unir los `DEL` repetidos (Task 9.1).

**Última corrección:** el arranque *standalone* con Valkey colgado y `requestTimeout` de 2 s o más lanzaba a los 2 s en vez de arrancar en modo caído; corregido con el `connectionTimeout` del cliente (§2). Desde ahí, solo un Critical o una pérdida de datos frena la 0.1.0.

**Queda para después de 0.1.0** (0.1.1, sin corregir):

- Un `SUBSCRIBE` en curso al cerrar puede dejar la línea `ERROR` de GLIDE.
- `release/consumer-check` se ejecuta sin verificación de dependencias.
- La KDoc de `write` no advierte del `write` anidado.
- `TwoInstancesExample` puede pasar sin probar los avisos si al usuario le falta `SET`.
- La KDoc que dice que un TLS erróneo arranca en modo caído no vale con plazos largos.
- La comprobación TCP puede alargar el arranque *standalone*.
- La KDoc de `tiered` no menciona `UNSUBSCRIBE`.
- Las dos pruebas de `BlockingCaller` exigen un solo fallo en vez de todos.
- `assertFailsTheCheck` acepta cualquier `IllegalStateException` que no sea una cancelación.

**Terminada cuando** pasan los comandos de `CLAUDE.md` y el proyecto externo (`release/consumer-check/run.sh`), y el README cubre los puntos 5 a 10.

Añadido tras la última revisión, también para después de 0.1.0:

- Con `requestTimeout` menor de 1 s, el plazo de conexión *standalone* queda por debajo de los 2 s de GLIDE; no debería bajar de 2 000 ms. Con plazos largos, una reconexión puede tardar más y alargar el modo caído (§3.3 habla de unos 5 s).
- `CHANGELOG.md` no recoge en *Known issues* la línea `ERROR` de un `SUBSCRIBE` en curso al cerrar.

### Task 9.3: Documentación del repositorio en inglés

**Objetivo:** que lo versionado esté en inglés. Empieza cuando el PR de la tarea 9.2 esté fusionado y termina antes de construir el *bundle* (decidido por el mantenedor, 2026-12-24).

**Alcance:** solo traducir, y cambiar en `CLAUDE.md` la regla del idioma. No se cambian reglas, decisiones ni código, y no se reescribe el historial. Los resúmenes al mantenedor siguen en español.

**Archivos** (lista sacada por búsqueda automática; hay que repasarla): `PLAN.md`, `CLAUDE.md`, `.claude/agents/cache-consistency-reviewer.md`, `docs/publicacion.md`, `docs/adr/*.md` (contenido y nombres), y los comentarios y mensajes de `.github/workflows/ci.yml`, `.github/dependabot.yml`, `.github/CODEOWNERS`, `.gitignore`, `gradle.properties`, `gradle/libs.versions.toml`, `docs/plan/allowed-doc-hosts.txt`, `build-logic/` y `scripts/`.

**Terminada cuando** pasan los comandos de `CLAUDE.md`, los enlaces siguen resolviendo y las comprobaciones que leen esos documentos siguen exigiendo lo mismo.
