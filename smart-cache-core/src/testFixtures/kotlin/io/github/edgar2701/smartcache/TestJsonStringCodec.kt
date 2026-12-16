// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.api.Codec
import io.github.edgar2701.smartcache.api.WireFormats
import java.nio.charset.StandardCharsets

// Anexo A (PLAN §11.2, T-R.1). Códec JSON solo para pruebas del sobre JSON en core (AT-E01, AT-E03).
public class TestJsonStringCodec : Codec<String> {
    public override val formatId: Int = WireFormats.JSON

    public override fun encode(value: String): ByteArray =
        "\"${escape(value)}\"".toByteArray(StandardCharsets.UTF_8)

    public override fun decode(bytes: ByteArray): String {
        val json = String(bytes, StandardCharsets.UTF_8)
        require(json.startsWith("\"") && json.endsWith("\"")) { "no es un literal JSON de cadena" }
        return unescape(json.substring(1, json.length - 1))
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun unescape(value: String): String =
        value.replace("\\\"", "\"").replace("\\\\", "\\")
}
