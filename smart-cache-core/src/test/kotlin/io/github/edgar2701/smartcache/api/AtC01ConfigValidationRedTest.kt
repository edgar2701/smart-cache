// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.RedStubs
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import java.time.Duration as JavaDuration

// AT-C01 (ACCEPTANCE-TESTS.md; PLAN T-5.9, PLAN-DEFECT-011). Prueba en rojo: la primera llamada, smartCacheManager, falla
// con TODO("T-5.1"). Cada caso comprueba la IllegalArgumentException; las llamadas que tocan TODO quedan fuera de las
// aserciones, en la primera línea.
// `gapWindow ≤ gapEpisodeWindow` se escribe con el valor derivado de PLAN §8 (PLAN-DEFECT-015). No hay método adicional:
// la regla 6 de trazabilidad exige un único @Tag por ID.
// Sin escribir: `maximumWeight` sin `weigher`, que no compila en Kotlin (PLAN-DEFECT-015, comprobado con el compilador).
@Suppress("ktlint:standard:function-naming")
class AtC01ConfigValidationRedTest {
    @Tag("AT-C01")
    @Tag("RED")
    @Test
    fun AT_C01_invalidConfiguration_failsFastWithClearMessage() {
        // Primera llamada: TODO("T-5.1") del manager, fuera de cualquier aserción.
        val manager = smartCacheManager(RedStubs.l2, RedStubs.bus, "demo")

        // keyPrefix: vacío, de 33 caracteres y con caracteres reservados.
        assertThrows(IllegalArgumentException::class.java) { smartCacheManager(RedStubs.l2, RedStubs.bus, "") }
        assertThrows(IllegalArgumentException::class.java) { smartCacheManager(RedStubs.l2, RedStubs.bus, "a".repeat(33)) }
        for (c in listOf('*', '?', '[', ']', '\\')) {
            assertThrows(IllegalArgumentException::class.java) { smartCacheManager(RedStubs.l2, RedStubs.bus, "a${c}b") }
            // Lo mismo para cacheName y schemaVersion.
            assertThrows(IllegalArgumentException::class.java) {
                manager.cache("a${c}b", KeyCodecs.string(), StringCodec())
            }
            assertThrows(IllegalArgumentException::class.java) {
                val builder = CacheConfig.builder<String, String>()
                builder.schemaVersion("a${c}b")
                builder.build()
            }
        }
        // cacheName con ':'.
        assertThrows(IllegalArgumentException::class.java) { manager.cache("a:b", KeyCodecs.string(), StringCodec()) }

        // instanceLabel con espacios.
        assertThrows(IllegalArgumentException::class.java) {
            smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") { instanceLabel("a b") }
        }

        // Caché: l1Ttl = 0 y l1Ttl > l2Ttl.
        assertThrows(IllegalArgumentException::class.java) {
            val builder = CacheConfig.builder<String, String>()
            builder.l1Ttl(0.seconds)
            builder.build()
        }
        assertThrows(IllegalArgumentException::class.java) {
            val builder = CacheConfig.builder<String, String>()
            builder.l2Ttl(10.minutes)
            builder.l1Ttl(20.minutes)
            builder.build()
        }

        // schemaVersion vacío.
        assertThrows(IllegalArgumentException::class.java) {
            val builder = CacheConfig.builder<String, String>()
            builder.schemaVersion("")
            builder.build()
        }

        // maximumEntries y maximumWeight a la vez.
        assertThrows(IllegalArgumentException::class.java) {
            val builder = CacheConfig.builder<String, String>()
            builder.maximumEntries(10L)
            builder.maximumWeight(10L, Weigher { _, value -> value.length })
            builder.build()
        }

        // Códec con formatId fuera de 0..255.
        assertThrows(IllegalArgumentException::class.java) {
            manager.cache(
                "users",
                KeyCodecs.string(),
                object : Codec<String> {
                    override val formatId: Int = 256

                    override fun encode(value: String): ByteArray = ByteArray(0)

                    override fun decode(bytes: ByteArray): String = ""
                },
            )
        }

        // Manager: heartbeatTimeout < 2 × heartbeatInterval × (1 + jitter); startTimeout ≥ heartbeatTimeout.
        assertThrows(IllegalArgumentException::class.java) {
            smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                heartbeat(JavaDuration.ofSeconds(5), JavaDuration.ofSeconds(6))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                heartbeat(JavaDuration.ofSeconds(1), JavaDuration.ofSeconds(4))
                startTimeout(JavaDuration.ofSeconds(4))
            }
        }

        // gapWindow ≤ gapEpisodeWindow. gapEpisodeWindow es derivado (PLAN §8: heartbeatInterval × (1 + HEARTBEAT_JITTER_RATIO),
        // no configurable). §5.6 exige gapWindow > ese valor; aquí gapWindow lo iguala, así que debe rechazarse.
        val gapEpisodeWindowMillis = Math.round(10_000 * (1 + SmartCacheDefaults.HEARTBEAT_JITTER_RATIO))
        assertThrows(IllegalArgumentException::class.java) {
            smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                heartbeat(JavaDuration.ofSeconds(10), JavaDuration.ofSeconds(60))
                gaps(3, JavaDuration.ofMillis(gapEpisodeWindowMillis))
            }
        }

        // Manager: invalidateAllTimeout = 0.
        assertThrows(IllegalArgumentException::class.java) {
            smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") { invalidateAllTimeout(JavaDuration.ZERO) }
        }

        // Cortacircuitos: l2FailuresToOpen = 0 y l2CircuitOpenMax < l2CircuitOpenInitial.
        assertThrows(IllegalArgumentException::class.java) {
            smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                circuit(0, JavaDuration.ofSeconds(1), JavaDuration.ofSeconds(2))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                circuit(3, JavaDuration.ofSeconds(10), JavaDuration.ofSeconds(5))
            }
        }
    }
}
