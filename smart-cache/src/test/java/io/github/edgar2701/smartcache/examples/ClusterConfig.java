// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import io.github.edgar2701.smartcache.ValkeyConfig;

public final class ClusterConfig {
    public static ValkeyConfig aclUserOnCluster() {
        return new ValkeyConfig(
                "valkey.internal", // any node of the cluster
                6379,
                "my-app", // username: the ACL user; null for the default user
                System.getenv("VALKEY_PASSWORD"), // password: required with a username
                true, // tls
                true); // cluster: false for a single server
    }
}
