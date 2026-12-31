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
