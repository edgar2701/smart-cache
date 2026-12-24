// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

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
