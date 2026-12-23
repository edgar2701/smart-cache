// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class User(
    @ProtoNumber(1) val id: Long,
    @ProtoNumber(2) val name: String,
    // A field added later: a new number and a default value.
    @ProtoNumber(3) val email: String = "",
)

/** Your own access to the source of truth. Both calls block, as JDBC does. */
interface UserRepository {
    fun find(id: Long): User?

    fun save(user: User)
}
