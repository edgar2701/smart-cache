# Valkey permissions

Back to the [README](../README.md). For `remote` and `tiered`.

## The ACL user

The ACL user needs:

| Mode | Commands | Access |
|---|---|---|
| `remote` | `PING`, `INFO`, `GET`, `SET`, `DEL` | keys `prefix:*` |
| `tiered` | the above, plus `PUBLISH`, `SUBSCRIBE`, `UNSUBSCRIBE` | also channel `prefix:inv` |
| either, on a cluster | plus `CLUSTER SLOTS` | on every node |

For `tiered` with the prefix `my-app`:

```text
ACL SETUSER my-app on >PASSWORD ~my-app:* resetchannels &my-app:inv -@all +ping +info +get +set +del +publish +subscribe +unsubscribe
```

On a [cluster](cluster.md), add `+cluster|slots` and run it on every node. The client also tries `CLIENT SETINFO` and `CLIENT SETNAME`; refusing them does no harm, although they show up in `ACL LOG`.

Without `PING` or `INFO` (or, on a cluster, `CLUSTER SLOTS`), startup throws. Without access to the keys, every order is refused. In `tiered`, without `SUBSCRIBE` or access to the channel the instance stays in outage mode; without `PUBLISH`, notices fail and are logged.

`UNSUBSCRIBE` is used only when a `tiered` instance closes, to withdraw its subscription. Without it everything works, but GLIDE writes one `ERROR` line to standard output (`Failed to unsubscribe`) on each close and the close takes about half a second longer.

## Connecting with an ACL user or to a cluster

Start with `ValkeyConfig.host(...)`, or with `ValkeyConfig.fromUrl(...)` if you have a URL; each `with...` returns a new configuration. To authenticate as the ACL user, use `withCredentials(username, password)` or a URL that already has them (without credentials you are the `default` user, and these permissions do not apply to you), and `withCluster(true)` for a [Valkey Cluster](cluster.md). If the environment variable with the password is not set, say so yourself, as these examples do: passing the missing value on would end in an unclear `NullPointerException`.

If your platform gives you a URL, use `ValkeyConfig.fromUrl(url)` instead of `ValkeyConfig.host(...)`: `rediss://user:password@host:6379`. `redis` and `valkey` connect without TLS; `rediss` and `valkeys`, with TLS. In the user and the password, percent-encode `@`, `/`, `?`, `#` and `%` (`p@ss` is `p%40ss`), and a `:` of the user. A database other than 0, a query or a fragment is rejected. The rest, a cluster included, is set with the `with...` functions.

Both modes always use Valkey database 0.

<!-- example: ClusterConfig.kt -->
```kotlin
import io.github.edgar2701.smartcache.ValkeyConfig

fun aclUserOnCluster(): ValkeyConfig =
    ValkeyConfig
        .host("valkey.internal") // any node of the cluster
        // The ACL user and its password; for the default user, use withPassword.
        .withCredentials("my-app", requireNotNull(System.getenv("VALKEY_PASSWORD")) { "VALKEY_PASSWORD is not set" })
        .withCluster(true) // leave it out for a single server
```

<!-- example: ClusterConfig.java -->
```java
import io.github.edgar2701.smartcache.ValkeyConfig;
import java.util.Objects;

public final class ClusterConfig {
    public static ValkeyConfig aclUserOnCluster() {
        String password = Objects.requireNonNull(System.getenv("VALKEY_PASSWORD"), "VALKEY_PASSWORD is not set");
        return ValkeyConfig.host("valkey.internal") // any node of the cluster
                // The ACL user and its password; for the default user, use withPassword.
                .withCredentials("my-app", password)
                .withCluster(true); // leave it out for a single server
    }
}
```

## TLS with a private CA or a client certificate

**A private CA and a client certificate** are set in `ValkeyConfig`.

`withTrustedCertificates(pem)` takes the CA certificates, in PEM format, that verify the server. They replace those of the system, so include every CA you need.

`withClientCertificate(certificatePem, privateKeyPem)` takes the client certificate, in PEM format, and its private key, which must be unencrypted (PKCS#8, PKCS#1 or SEC1) and in PEM format. Keep the line breaks of the PEM: if they were lost, for example in an environment variable, it is rejected.

The key is treated like the password: it is never logged, never in an exception, and not in `toString()`. Valkey asks for a client certificate by default (`tls-auth-clients yes`).

`ValkeyConfig` keeps a copy of the PEM, so to renew a CA or a client certificate, switch like this:

1. Build a new `ValkeyConfig` with the new PEM, and create a new `SmartCaches` with it, with a listener.
2. Check that it connected. With a wrong certificate, on a single server, it can start in outage mode without throwing (with a `requestTimeout` of more than about 5 s it may throw instead). Then its listener receives `onOutageStarted` with `atStartup` true. The listener runs on another thread, so the event can arrive before or shortly after `remote` or `tiered` returns. The log has a `WARNING`. Wait a few seconds before you decide, and do not look only once right after creating it. If that happens, close the new one and keep the old one. On a cluster it throws.
3. Create the caches again from the new `SmartCaches`, and move your services to them. The caches of a closed `SmartCaches` throw `IllegalStateException`.
4. When no `write` is running on the old one, close it.

Both can live at the same time, with the same prefix.

`withTls(false)` is still not the way out, because it sends the password in clear text.
