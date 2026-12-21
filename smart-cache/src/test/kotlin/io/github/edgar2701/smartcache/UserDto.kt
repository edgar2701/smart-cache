// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.serialization.Serializable

/** Value class for tests of values that go to L2 as protobuf. */
@Serializable
data class UserDto(
    val id: String,
    val name: String,
)
