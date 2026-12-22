// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.UserDto
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.reflect.typeOf

/**
 * Runs only in the `testWithoutProtobuf` Gradle task, whose runtime classpath has no protobuf-java. This class must not
 * reference any com.google.protobuf type.
 */
class ValueCodecNoProtobufTest {
    @Test
    fun `protobuf-java is really absent from the classpath`() {
        assertThrows<ClassNotFoundException> { Class.forName("com.google.protobuf.MessageLite") }
    }

    @Test
    fun `String codec works without protobuf-java`() {
        val c = valueCodecFor<String>(typeOf<String>())
        assertEquals("hola", c.decode(c.encode("hola")))
    }

    @Test
    fun `ByteArray codec works without protobuf-java`() {
        val c = valueCodecFor<ByteArray>(typeOf<ByteArray>())
        assertArrayEquals(byteArrayOf(1, 2, 3), c.decode(c.encode(byteArrayOf(1, 2, 3))))
    }

    @Test
    fun `Serializable class codec works without protobuf-java`() {
        val c = valueCodecFor<UserDto>(typeOf<UserDto>())
        assertEquals(UserDto("u1", "Ana"), c.decode(c.encode(UserDto("u1", "Ana"))))
    }

    @Test
    fun `List codec works without protobuf-java`() {
        val c = valueCodecFor<List<UserDto>>(typeOf<List<UserDto>>())
        val users = listOf(UserDto("u1", "Ana"), UserDto("u2", "Luis"))
        assertEquals(users, c.decode(c.encode(users)))
    }

    @Test
    fun `detecting a protoc class does not throw NoClassDefFoundError`() {
        // A type that is not a protoc class goes through detection and ends in the normal rejection.
        assertThrows<IllegalArgumentException> { valueCodecFor<Any>(typeOf<Thread>()) }
    }
}
