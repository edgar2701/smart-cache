// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import java.time.Duration

/** Skeleton, task 4: the real class comes with the implementation. */
public class ValkeyConfig
    @JvmOverloads
    constructor(
        host: String,
        port: Int = 6379,
        username: String? = null,
        password: String? = null,
        tls: Boolean = true,
        cluster: Boolean = false,
        requestTimeout: Duration = Duration.ofSeconds(1),
    ) {
        internal val host: String = TODO("task 4")
        internal val port: Int = TODO("task 4")
        internal val username: String? = TODO("task 4")
        internal val password: String? = TODO("task 4")
        internal val tls: Boolean = TODO("task 4")
        internal val cluster: Boolean = TODO("task 4")
        internal val requestTimeout: Duration = TODO("task 4")

        override fun toString(): String = TODO("task 4")
    }
