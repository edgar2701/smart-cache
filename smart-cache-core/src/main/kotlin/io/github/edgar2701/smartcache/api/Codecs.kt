// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import java.nio.charset.Charset
import java.util.UUID

// Códecs base (PLAN T-2.4, §5.2, §5.4; PLAN-DEFECT-006). Esqueleto de T-R.2a: las firmas son las del Anexo A; los cuerpos
// son TODO("T-2.4"). Los usan SmartCacheApi.kt (Codec, KeyCodec) y AsyncApi.kt (fachada Java); TestJsonStringCodec es una
// fixture aparte y no se sustituye.

/** Bytes sin interpretar (`formatId` OPAQUE). */
public class ByteArrayCodec : Codec<ByteArray> {
    override fun encode(value: ByteArray): ByteArray = TODO("T-2.4")

    override fun decode(bytes: ByteArray): ByteArray = TODO("T-2.4")
}

/** Cadenas en el [charset] indicado (`formatId` OPAQUE). Por defecto UTF-8 (PLAN §5.4). */
public class StringCodec
    @JvmOverloads
    constructor(
        public val charset: Charset = Charsets.UTF_8,
    ) : Codec<String> {
        override fun encode(value: String): ByteArray = TODO("T-2.4")

        override fun decode(bytes: ByteArray): String = TODO("T-2.4")
    }

/** Códecs de clave de uso común (PLAN §5.4, PLAN-DEFECT-006). Se llaman como funciones: `KeyCodecs.string()`. */
public object KeyCodecs {
    @JvmStatic
    public fun string(): KeyCodec<String> =
        object : KeyCodec<String> {
            override fun encode(key: String): String = TODO("T-2.4")
        }

    @JvmStatic
    public fun long(): KeyCodec<Long> =
        object : KeyCodec<Long> {
            override fun encode(key: Long): String = TODO("T-2.4")
        }

    @JvmStatic
    public fun uuid(): KeyCodec<UUID> =
        object : KeyCodec<UUID> {
            override fun encode(key: UUID): String = TODO("T-2.4")
        }
}
