// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets

// AT-K11 (ACCEPTANCE-TESTS.md; PLAN T-2.4). Prueba en rojo: falla por el TODO("T-2.4") de los códecs.
// El nombre del método lleva el ID para RedScan; ktlint no admite ese estilo de nombre, de ahí el @Suppress.
@Suppress("ktlint:standard:function-naming")
class AtK11CodecsRedTest {
    @Tag("AT-K11")
    @Tag("RED")
    @Test
    fun AT_K11_stringAndByteArrayCodecs_roundTrip() {
        val html = "<p>Ángel &amp; café</p>"
        val utf8 = StringCodec(StandardCharsets.UTF_8)
        val latin1 = StringCodec(StandardCharsets.ISO_8859_1)
        val bytes = ByteArrayCodec()
        val raw = byteArrayOf(0x00, 0xFF.toByte(), 0x7F, 0x80.toByte())

        assertArrayEquals(html.toByteArray(StandardCharsets.UTF_8), utf8.encode(html))
        assertEquals(html, utf8.decode(utf8.encode(html)))
        assertArrayEquals("café".toByteArray(StandardCharsets.ISO_8859_1), latin1.encode("café"))
        assertEquals("café", latin1.decode(latin1.encode("café")))
        assertArrayEquals(raw, bytes.decode(bytes.encode(raw)))
        assertEquals(WireFormats.OPAQUE, utf8.formatId)
        assertEquals(WireFormats.OPAQUE, latin1.formatId)
        assertEquals(WireFormats.OPAQUE, bytes.formatId)
    }
}
