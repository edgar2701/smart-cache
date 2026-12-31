# Valkey Cluster

Back to the [README](../README.md). For `remote` and `tiered`.

Pass `withCluster(true)` to `ValkeyConfig`, with the address of any node: see the [connection example](permissions.md#connecting-with-an-acl-user-or-to-a-cluster). On a cluster the ACL user also needs `CLUSTER SLOTS`, on every node: see [permissions](permissions.md#the-acl-user).

## At startup

`remote` and `tiered` block until Valkey answers or is found not to answer. On a cluster, the library first tries a TCP connection to the addresses of `host`. If none answers, it starts in outage mode. **If any accepts the connection and the client then fails to connect, for whatever reason, it throws.** Examples: a wrong TLS setting or certificate, a node that takes more than 30 s to answer, or a proxy or load balancer that accepts connections in front of a cluster that is down.

The certificate of each node must cover the address or name that the node announces. Otherwise the client is created, but the orders to the other nodes time out. With `cluster-announce-hostname` and `cluster-preferred-endpoint-type hostname` on the nodes, it works (measured).

## While it runs

- With **one primary down**, the instance can alternate between normal and outage mode every 5 s. Each turn empties its memory and writes two log lines. With a listener, each turn also sends its events, `onOutageStarted` and `onOutageEnded`: do not raise an alert for each one.
- During a normal restart of a cluster that was down when the instance started, the log can show **once** a `WARNING` saying that the failure is not an outage and to check credentials and configuration, if a node accepts TCP before the cluster is ready. The instance keeps trying.
- If the node of `host` goes down and the rest of the cluster keeps working, the instance keeps using the cluster. Until that node is back, though, an order that Valkey refuses, other than a read, puts the instance in outage mode, and a `DEL` refused every time (permissions) keeps it there. So does a refused read if the user cannot read the keys of the prefix, or if the key has braces that do not form a hash tag. An instance that **starts** while no address of `host` answers stays in outage mode until one does: use a `host` that resolves to several nodes.

What the caches do without Valkey is in [When Valkey fails](valkey-down.md#when-valkey-fails).
