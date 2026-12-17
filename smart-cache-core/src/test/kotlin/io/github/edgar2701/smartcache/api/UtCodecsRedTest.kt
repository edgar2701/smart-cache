// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.util.UUID

// UT-CODECS (ACCEPTANCE-TESTS.md; PLAN T-2.4). Prueba en rojo: falla por el primer TODO("T-2.4") que alcance.
// Las codificaciones de clave esperadas son la representación de texto natural de cada tipo (PLAN-DEFECT-006).
// El nombre del método lleva el ID para RedScan (PLAN §9.3); ktlint no admite ese estilo de nombre, de ahí el @Suppress.
@Suppress("ktlint:standard:function-naming")
class UtCodecsRedTest {
    @Tag("UT-CODECS")
    @Tag("RED")
    @Test
    fun UT_CODECS_keyCodecs_typeRef_stringCharset() {
        val id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
        assertEquals("order-7", KeyCodecs.string().encode("order-7"))
        assertEquals("42", KeyCodecs.long().encode(42L))
        assertEquals("123e4567-e89b-12d3-a456-426614174000", KeyCodecs.uuid().encode(id))

        // @JvmSuppressWildcards: sin él, Kotlin emite `? extends` en la firma y el nombre del tipo no coincide.
        val type = object : TypeRef<Map<String, @JvmSuppressWildcards List<Int>>>() {}.type
        assertEquals("java.util.Map<java.lang.String, java.util.List<java.lang.Integer>>", type.typeName)

        assertEquals(1, StringCodec(StandardCharsets.ISO_8859_1).encode("ñ").size)
        assertEquals(2, StringCodec(StandardCharsets.UTF_8).encode("ñ").size)
    }
}
