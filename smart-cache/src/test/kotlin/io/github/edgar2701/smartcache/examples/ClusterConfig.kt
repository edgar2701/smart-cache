// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.ValkeyConfig

fun aclUserOnCluster(): ValkeyConfig =
    ValkeyConfig(
        host = "valkey.internal", // any node of the cluster
        username = "my-app", // the ACL user; leave it out for the default user
        password = System.getenv("VALKEY_PASSWORD"), // required with a username
        cluster = true, // leave it out for a single server
    )
