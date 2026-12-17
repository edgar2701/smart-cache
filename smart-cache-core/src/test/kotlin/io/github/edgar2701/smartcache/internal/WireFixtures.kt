// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import java.io.File
import java.util.UUID
import kotlin.random.Random

// Datos compartidos por AT-D11 y UT-FUZZ-WIRE (PLAN §7.3): mensajes válidos y el corpus de regresión de
// src/test/resources/wire-corpus (un archivo por caso; el primero, 01-version-99, es la única versión futura).
internal object WireFixtures {
    const val MIN_CORPUS_FILES: Int = 20

    private const val CORPUS_DIR: String = "wire-corpus"

    val ORIGIN: UUID = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")

    fun validMessages(): List<WireMessage> =
        listOf(
            WireMessage("INVALIDATE", ORIGIN, 1L, 1_700_000_000_000L, "orders", "1~f1c0", listOf("YQ")),
            WireMessage("INVALIDATE", ORIGIN, 2L, 1_700_000_000_001L, "orders", "1~f1c0", listOf("YQ", "Yg")),
            WireMessage("INVALIDATE_ALL", ORIGIN, 3L, 1_700_000_000_002L, "*", "", emptyList()),
            WireMessage("HEARTBEAT", ORIGIN, 4L, 1_700_000_000_003L, "*", "", emptyList()),
        )

    /** Pares (nombre del archivo, bytes) del corpus, ordenados por nombre. */
    fun loadCorpus(): List<Pair<String, ByteArray>> {
        val url =
            WireFixtures::class.java.classLoader.getResource(CORPUS_DIR)
                ?: error("falta $CORPUS_DIR en los recursos de prueba")
        return File(url.toURI())
            .listFiles()
            .orEmpty()
            .filter { it.isFile }
            .sortedBy { it.name }
            .map { it.name to it.readBytes() }
    }

    /** Una, dos o tres mutaciones sobre [original]: tabulador extra, byte borrado o cambiado, byte no UTF-8, número enorme o truncado. */
    fun mutate(
        original: ByteArray,
        random: Random,
    ): ByteArray {
        if (original.isEmpty()) return byteArrayOf(random.nextInt(256).toByte())
        val bytes = original.toMutableList()
        repeat(1 + random.nextInt(3)) {
            when (random.nextInt(6)) {
                0 -> bytes.add(random.nextInt(bytes.size + 1), '\t'.code.toByte())
                1 -> bytes.removeAt(random.nextInt(bytes.size))
                2 -> bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte()
                3 -> bytes.add(random.nextInt(bytes.size + 1), 0xFF.toByte())
                4 -> bytes.addAll(random.nextInt(bytes.size + 1), "99999999999999999999999".toByteArray().toList())
                else -> bytes.subList(random.nextInt(bytes.size), bytes.size).clear()
            }
            if (bytes.isEmpty()) bytes.add(random.nextInt(256).toByte())
        }
        return bytes.toByteArray()
    }
}
