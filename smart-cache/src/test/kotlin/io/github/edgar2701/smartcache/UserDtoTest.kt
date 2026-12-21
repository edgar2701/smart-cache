// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UserDtoTest {
    @Test
    fun `is a value class with structural equality`() {
        assertEquals(UserDto("1", "Ada"), UserDto("1", "Ada"))
        assertEquals(UserDto("1", "Grace"), UserDto("1", "Ada").copy(name = "Grace"))
    }

    @Test
    fun `survives a protobuf round trip`() {
        val user = UserDto("42", "Ada")

        val bytes = ProtoBuf.encodeToByteArray(user)

        assertEquals(user, ProtoBuf.decodeFromByteArray<UserDto>(bytes))
    }
}
