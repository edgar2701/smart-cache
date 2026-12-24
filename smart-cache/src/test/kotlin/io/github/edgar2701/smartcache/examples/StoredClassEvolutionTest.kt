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

    @Serializable
    enum class Color { RED, BLUE }

    @Serializable
    enum class ColorWithGreen { RED, GREEN, BLUE }

    @Serializable
    enum class NumberedColor {
        @ProtoNumber(0)
        RED,

        @ProtoNumber(1)
        BLUE,
    }

    @Serializable
    enum class NumberedColorWithGreen {
        @ProtoNumber(0)
        RED,

        @ProtoNumber(2)
        GREEN,

        @ProtoNumber(1)
        BLUE,
    }

    @Serializable
    data class Painted(
        val color: Color,
    )

    @Serializable
    data class PaintedWithGreen(
        val color: ColorWithGreen,
    )

    @Serializable
    data class NumberedPainted(
        val color: NumberedColor,
    )

    @Serializable
    data class NumberedPaintedWithGreen(
        val color: NumberedColorWithGreen,
    )

    @Serializable
    open class Animal(
        val legs: Int,
    )

    @Serializable
    class Dog(
        val name: String,
    ) : Animal(4)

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

    @Test
    fun `an enum without ProtoNumber is stored by position, so a constant inserted in the middle is read wrong`() {
        val bytes = codec<Painted>().encode(Painted(Color.BLUE))
        assertEquals(PaintedWithGreen(ColorWithGreen.GREEN), codec<PaintedWithGreen>().decode(bytes))
    }

    @Test
    fun `an enum with ProtoNumber keeps its value when a constant is inserted`() {
        val bytes = codec<NumberedPainted>().encode(NumberedPainted(NumberedColor.BLUE))
        assertEquals(
            NumberedPaintedWithGreen(NumberedColorWithGreen.BLUE),
            codec<NumberedPaintedWithGreen>().decode(bytes),
        )
    }

    @Test
    fun `a subclass of an open class comes back as the open class, with no error`() {
        val codec = codec<Animal>()
        assertEquals(Animal::class, codec.decode(codec.encode(Dog("Rex")))::class)
    }

    @Test
    fun `a final subclass of a sealed type comes back as itself`() {
        val codec = codec<Shape>()
        assertEquals(Square(1), codec.decode(codec.encode(Square(1))))
    }
}
