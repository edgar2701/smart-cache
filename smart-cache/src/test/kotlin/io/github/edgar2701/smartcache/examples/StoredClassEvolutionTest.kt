// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalSerializationApi::class)

package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.internal.valueCodecFor
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.reflect.typeOf

/** What the README says about changing a stored class. */
class StoredClassEvolutionTest {
    /** `User` before `email` was added. */
    @Serializable
    data class OldUser(
        @ProtoNumber(1) val id: Long,
        @ProtoNumber(2) val name: String,
    )

    @Serializable
    data class NameFirst(
        val first: String,
        val last: String,
    )

    @Serializable
    data class NameSwapped(
        val last: String,
        val first: String,
    )

    @Serializable
    sealed interface Shape

    @Serializable
    data class Square(
        val side: Int,
    ) : Shape

    @Serializable
    @SerialName("circle")
    data class Circle(
        val radius: Int,
    ) : Shape

    private inline fun <reified T> codec() = valueCodecFor<T>(typeOf<T>())

    @Test
    fun `a numbered field with a default is compatible both ways`() {
        val old = codec<OldUser>()
        val new = codec<User>()
        assertEquals(User(1, "Ada", ""), new.decode(old.encode(OldUser(1, "Ada"))))
        assertEquals(OldUser(1, "Ada"), old.decode(new.encode(User(1, "Ada", "a"))))
    }

    @Test
    fun `reordering fields without ProtoNumber reads them swapped, with no error`() {
        val bytes = codec<NameFirst>().encode(NameFirst("Ada", "Lovelace"))
        assertEquals(NameSwapped(last = "Ada", first = "Lovelace"), codec<NameSwapped>().decode(bytes))
    }

    @Test
    fun `a sealed subclass is stored by its serial name, which SerialName fixes`() {
        val codec = codec<Shape>()
        assertTrue(Square::class.qualifiedName!! in codec.encode(Square(1)).decodeToString())
        val circle = codec.encode(Circle(1)).decodeToString()
        assertTrue("circle" in circle)
        assertTrue(Circle::class.qualifiedName!! !in circle)
    }
}
