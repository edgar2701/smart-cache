// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalSerializationApi::class)

package io.github.edgar2701.smartcache.internal

import com.google.protobuf.MessageLite
import com.google.protobuf.Timestamp
import io.github.edgar2701.smartcache.UserDto
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.reflect.KType
import kotlin.reflect.typeOf

@Serializable
private data class WithNullable(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val note: String?,
)

@Serializable
private sealed class Shape {
    @Serializable
    class Circle(
        @ProtoNumber(1) val r: Int,
    ) : Shape()
}

@Serializable
private class ShapeHolder(
    @ProtoNumber(1) val shape: Shape,
)

@Serializable
private class RawNumber(
    @ProtoNumber(1) val n: Int,
)

@Serializable
private class GuardedNumber(
    @ProtoNumber(1) val n: Int,
) {
    init {
        check(n != -5) { "bad number $n" }
        if (n == 99) throw TestError()
    }
}

private class TestError : Error()

/** A protoc-like class whose getDefaultInstance fails: a real MessageLite subclass that cannot be used. */
abstract class BrokenMessage : MessageLite {
    companion object {
        @JvmStatic
        fun getDefaultInstance(): BrokenMessage = throw IllegalStateException("boom")
    }
}

@Serializable
private data class ProfileV1(
    @ProtoNumber(1) val id: String,
)

@Serializable
private data class ProfileV2(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val nickname: String = "none",
)

private class NotSerializable(
    val x: Int,
)

class ValueCodecTest {
    private inline fun <reified T> codec(): ValueCodec<T> = valueCodecFor(typeOf<T>())

    private fun <T> ValueCodec<T>.roundTrip(value: T): T = decode(encode(value))

    // --- Round trip of every type in the §2.1 table, of List<User> and of a class with a nullable property ---

    @Test
    fun `round trip String`() {
        val c = codec<String>()
        assertEquals("héllo ñ 日本 😀", c.roundTrip("héllo ñ 日本 😀"))
        assertEquals("", c.roundTrip(""))
        assertArrayEquals("abc".toByteArray(Charsets.UTF_8), c.encode("abc"))
    }

    @Test
    fun `round trip ByteArray`() {
        val c = codec<ByteArray>()
        val bytes = byteArrayOf(0, 1, -1, 127, -128)
        assertArrayEquals(bytes, c.roundTrip(bytes))
        assertArrayEquals(byteArrayOf(), c.roundTrip(byteArrayOf()))
        assertArrayEquals(bytes, c.encode(bytes))
    }

    @Test
    fun `round trip Serializable class`() {
        val c = codec<UserDto>()
        assertEquals(UserDto("u1", "Ana"), c.roundTrip(UserDto("u1", "Ana")))
        assertEquals(UserDto("", ""), c.roundTrip(UserDto("", "")))
    }

    @Test
    fun `round trip protoc class`() {
        val c = codec<Timestamp>()
        val ts =
            Timestamp
                .newBuilder()
                .setSeconds(1_700_000_000L)
                .setNanos(123)
                .build()
        assertEquals(ts, c.roundTrip(ts))
        assertEquals(Timestamp.getDefaultInstance(), c.roundTrip(Timestamp.getDefaultInstance()))
        assertArrayEquals(ts.toByteArray(), c.encode(ts))
    }

    @Test
    fun `round trip List of Serializable class`() {
        val c = codec<List<UserDto>>()
        val users = listOf(UserDto("u1", "Ana"), UserDto("u2", "Luis"), UserDto("u3", ""))
        assertEquals(users, c.roundTrip(users))
        assertEquals(listOf(UserDto("u1", "Ana")), c.roundTrip(listOf(UserDto("u1", "Ana"))))
    }

    @Test
    fun `an empty List of Serializable class is not null and round trips`() {
        val c = codec<List<UserDto>>()
        assertEquals(emptyList<UserDto>(), c.roundTrip(emptyList()))
    }

    @Test
    fun `round trip class with a nullable property`() {
        val c = codec<WithNullable>()
        assertEquals(WithNullable("a", null), c.roundTrip(WithNullable("a", null)))
        assertEquals(WithNullable("a", "n"), c.roundTrip(WithNullable("a", "n")))
    }

    // --- A new field with a default value reads both ways ---

    @Test
    fun `new field with default reads old bytes with the new class`() {
        val oldBytes = codec<ProfileV1>().encode(ProfileV1("p1"))
        assertEquals(ProfileV2("p1", "none"), codec<ProfileV2>().decode(oldBytes))
    }

    @Test
    fun `new field with default reads new bytes with the old class`() {
        val newBytes = codec<ProfileV2>().encode(ProfileV2("p1", "pepe"))
        assertEquals(ProfileV1("p1"), codec<ProfileV1>().decode(newBytes))
    }

    // --- Resolution order ---

    @Test
    fun `a nullable KType resolves to the codec of its class`() {
        val c = codec<String?>()
        assertEquals("x", c.roundTrip("x"))
    }

    // --- Unsupported types are rejected ---

    private fun assertRejected(
        type: KType,
        name: String,
    ) {
        val e = assertThrows<IllegalArgumentException> { valueCodecFor<Any>(type) }
        val message = e.message.orEmpty()
        assertTrue(name in message, "message must name the type: $message")
        assertTrue("@Serializable" in message, "message must explain @Serializable: $message")
        assertTrue("protoc" in message, "message must explain protoc: $message")
        assertTrue("String" in message && "ByteArray" in message, "message must mention String and ByteArray: $message")
    }

    @Test
    fun `rejects a class that is not Serializable`() = assertRejected(typeOf<NotSerializable>(), "NotSerializable")

    @Test
    fun `rejects Any`() = assertRejected(typeOf<Any>(), "Any")

    @Test
    fun `rejects Int`() = assertRejected(typeOf<Int>(), "Int")

    @Test
    fun `rejects Map`() = assertRejected(typeOf<Map<String, String>>(), "Map")

    @Test
    fun `rejects List of a class that is not Serializable`() = assertRejected(typeOf<List<NotSerializable>>(), "NotSerializable")

    // --- Unreadable bytes ---

    private fun assertNoLeak(
        e: Throwable,
        bytes: ByteArray,
    ) {
        assertNull(e.cause, "the cause must never be attached")
        assertEquals(UnreadableValueException.MESSAGE, e.message)
        var t: Throwable? = e
        while (t != null) {
            val m = t.message.orEmpty()
            assertFalse(String(bytes, Charsets.ISO_8859_1) in m, "message leaks the bytes: $m")
            assertFalse(String(bytes, Charsets.UTF_8) in m, "message leaks the bytes: $m")
            assertFalse(bytes.joinToString("") { "%02x".format(it) } in m.lowercase(), "message leaks the hex: $m")
            assertFalse(bytes.contentToString() in m, "message leaks the content: $m")
            t = t.cause
        }
    }

    private val garbage = "secret-token-123 \u00ff\u00fe".toByteArray(Charsets.ISO_8859_1)

    @Test
    fun `unreadable bytes for a Serializable class raise UnreadableValueException without the bytes`() {
        val e = assertThrows<UnreadableValueException> { codec<UserDto>().decode(garbage) }
        assertNoLeak(e, garbage)
        assertEquals(UnreadableValueException.MESSAGE, e.message)
    }

    @Test
    fun `truncated bytes for a Serializable class raise UnreadableValueException`() {
        val full = codec<UserDto>().encode(UserDto("u1", "Ana the long name"))
        val truncated = full.copyOf(full.size - 4)
        val e = assertThrows<UnreadableValueException> { codec<UserDto>().decode(truncated) }
        assertNoLeak(e, truncated)
    }

    @Test
    fun `unreadable bytes for a List raise UnreadableValueException`() {
        val e = assertThrows<UnreadableValueException> { codec<List<UserDto>>().decode(garbage) }
        assertNoLeak(e, garbage)
    }

    @Test
    fun `unreadable bytes for a protoc class raise UnreadableValueException without the bytes`() {
        val e = assertThrows<UnreadableValueException> { codec<Timestamp>().decode(garbage) }
        assertNoLeak(e, garbage)
        assertEquals(UnreadableValueException.MESSAGE, e.message)
    }

    @Test
    fun `invalid UTF-8 for String raises UnreadableValueException without the bytes`() {
        val invalid = byteArrayOf(0x61, 0xC3.toByte(), 0x28)
        val e = assertThrows<UnreadableValueException> { codec<String>().decode(invalid) }
        assertNoLeak(e, invalid)
    }

    // --- Fix round 1: no cause, every RuntimeException is unreadable, rejection at creation ---

    private fun discriminator(name: String): ByteArray {
        val n = name.toByteArray()
        return byteArrayOf(0x0A, n.size.toByte()) + n + byteArrayOf(0x12, 0x00)
    }

    @Test
    fun `unknown sealed discriminator raises a fixed exception without cause`() {
        val bytes = discriminator("LeakyDiscriminatorName")
        val e = assertThrows<UnreadableValueException> { codec<Shape>().decode(bytes) }
        assertNoLeak(e, bytes)
        assertFalse("LeakyDiscriminatorName" in e.message.orEmpty())
    }

    @Test
    fun `a failure with a field value in its message raises a fixed exception without cause`() {
        val bytes = byteArrayOf(0x0A, (2 + 17 + 2).toByte()) + discriminator("FieldValueLeakName")
        val e = assertThrows<UnreadableValueException> { codec<ShapeHolder>().decode(bytes) }
        assertNoLeak(e, bytes)
        assertFalse("FieldValueLeakName" in e.message.orEmpty())
    }

    @Test
    fun `truncated protoc payload raises a fixed exception without cause`() {
        val ts =
            Timestamp
                .newBuilder()
                .setSeconds(1_700_000_000L)
                .setNanos(123456)
                .build()
                .toByteArray()
        val truncated = ts.copyOf(ts.size - 2)
        val e = assertThrows<UnreadableValueException> { codec<Timestamp>().decode(truncated) }
        assertNoLeak(e, truncated)
    }

    @Test
    fun `malformed payloads raise UnreadableValueException`() {
        val payloads =
            listOf(
                ByteArray(10) { 0xFF.toByte() },
                byteArrayOf(0x0A, 0x7F),
                byteArrayOf(0x0A, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x0F),
                byteArrayOf(0x0A),
            )
        for (bytes in payloads) {
            assertThrows<UnreadableValueException>(bytes.contentToString()) { codec<UserDto>().decode(bytes) }
            assertThrows<UnreadableValueException>(bytes.contentToString()) { codec<List<UserDto>>().decode(bytes) }
        }
    }

    @Test
    fun `an exception thrown by an init block is unreadable bytes`() {
        val bytes = codec<RawNumber>().encode(RawNumber(-5))
        val e = assertThrows<UnreadableValueException> { codec<GuardedNumber>().decode(bytes) }
        assertNoLeak(e, bytes)
        assertFalse("bad number" in e.message.orEmpty())
    }

    @Test
    fun `an Error during decode is rethrown untouched`() {
        val bytes = codec<RawNumber>().encode(RawNumber(99))
        assertThrows<TestError> { codec<GuardedNumber>().decode(bytes) }
    }

    @Test
    fun `rejects Set of Serializable class`() = assertRejected(typeOf<Set<UserDto>>(), "Set")

    @Test
    fun `rejects ArrayList of Serializable class`() = assertRejected(typeOf<ArrayList<UserDto>>(), "ArrayList")

    @Test
    fun `rejects List with nullable elements`() = assertRejected(typeOf<List<UserDto?>>(), "UserDto")

    @Test
    fun `rejects List of List`() = assertRejected(typeOf<List<List<UserDto>>>(), "List")

    @Test
    fun `rejects List of String`() = assertRejected(typeOf<List<String>>(), "String")

    @Test
    fun `rejects List of Map`() = assertRejected(typeOf<List<Map<String, String>>>(), "Map")

    @Test
    fun `rejects a nullable Serializable class`() = assertRejected(typeOf<UserDto?>(), "UserDto")

    @Test
    fun `a MessageLite class that cannot be used is rejected naming the class and keeping the cause`() {
        val e = assertThrows<IllegalArgumentException> { valueCodecFor<Any>(typeOf<BrokenMessage>()) }
        assertTrue("BrokenMessage" in e.message.orEmpty(), e.message)
        assertTrue(e.cause != null)
    }
}
