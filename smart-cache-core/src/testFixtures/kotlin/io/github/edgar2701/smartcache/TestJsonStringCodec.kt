// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.api.Codec
import io.github.edgar2701.smartcache.api.WireFormats
import java.nio.charset.StandardCharsets

// Anexo A (PLAN §11.2, T-R.1). Códec JSON solo para pruebas del sobre JSON en core (AT-E01, AT-E03).
public class TestJsonStringCodec : Codec<String> {
    public override val formatId: Int = WireFormats.JSON

    public override fun encode(value: String): ByteArray = "\"${escape(value)}\"".toByteArray(StandardCharsets.UTF_8)

    public override fun decode(bytes: ByteArray): String {
        val json = String(bytes, StandardCharsets.UTF_8)
        require(json.startsWith("\"") && json.endsWith("\"")) { "no es un literal JSON de cadena" }
        return unescape(json.substring(1, json.length - 1))
    }

    private fun escape(value: String): String {
        val out = StringBuilder(value.length + 2)
        for (c in value) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c == '\b' -> out.append("\\b")
                c == '\u000C' -> out.append("\\f")
                c < ' ' -> out.append("\\u%04x".format(c.code))
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    private fun unescape(value: String): String {
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c != '\\') {
                out.append(c)
                i++
                continue
            }
            require(i + 1 < value.length) { "escape incompleto" }
            val e = value[i + 1]
            if (e == 'u') {
                require(i + 6 <= value.length) { "escape \\u incompleto" }
                out.append(value.substring(i + 2, i + 6).toInt(16).toChar())
                i += 6
                continue
            }
            out.append(
                when (e) {
                    '"', '\\', '/' -> e
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    'b' -> '\b'
                    'f' -> '\u000C'
                    else -> throw IllegalArgumentException("escape no válido")
                },
            )
            i += 2
        }
        return out.toString()
    }
}
