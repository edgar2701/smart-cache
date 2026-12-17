// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.RedStubs
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import java.time.Duration as JavaDuration

// AT-C01 (ACCEPTANCE-TESTS.md; PLAN T-5.9, PLAN-DEFECT-011). Prueba en rojo: la primera llamada, smartCacheManager, falla
// con TODO("T-5.1"). Cada caso comprueba la IllegalArgumentException; las llamadas que tocan TODO quedan fuera de las
// aserciones, en la primera línea. Los casos van en un `assertAll` (un fallo no oculta a los demás) en un único método; la fila pide
// `@TestFactory`, pero RedScan y la regla 6 trabajan con un método por ID. El mensaje se comprueba como no vacío y sin el valor
// centinela del consumidor; que "nombra el parámetro y la regla" lo concreta T-5.1 al implementar los mensajes.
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
        val manager = smartCacheManager(RedStubs.l2, RedStubs.loopbackBus(), "demo")
        runBlocking { manager.start() }

        val cases = mutableListOf<Executable>()

        // keyPrefix: vacío, de 33 caracteres y con caracteres reservados (con un valor centinela que el mensaje no puede repetir).
        cases += rejects { smartCacheManager(RedStubs.l2, RedStubs.bus, "") }
        cases += rejects(SENTINEL) { smartCacheManager(RedStubs.l2, RedStubs.bus, SENTINEL.padEnd(33, 'a')) }
        for (c in listOf('*', '?', '[', ']', '\\')) {
            cases += rejects(SENTINEL) { smartCacheManager(RedStubs.l2, RedStubs.bus, "$SENTINEL${c}b") }
            // Lo mismo para cacheName y schemaVersion.
            cases += rejects(SENTINEL) { manager.cache("$SENTINEL${c}b", KeyCodecs.string(), StringCodec()) }
            cases +=
                rejects(SENTINEL) {
                    val builder = CacheConfig.builder<String, String>()
                    builder.schemaVersion("$SENTINEL${c}b")
                    builder.build()
                }
        }
        // cacheName con ':'.
        cases += rejects(SENTINEL) { manager.cache("$SENTINEL:b", KeyCodecs.string(), StringCodec()) }

        // instanceLabel con espacios.
        cases += rejects(SENTINEL) { smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") { instanceLabel("$SENTINEL b") } }

        // Caché: l1Ttl = 0 y l1Ttl > l2Ttl.
        cases +=
            rejects {
                val builder = CacheConfig.builder<String, String>()
                builder.l1Ttl(0.seconds)
                builder.build()
            }
        cases +=
            rejects {
                val builder = CacheConfig.builder<String, String>()
                builder.l2Ttl(10.minutes)
                builder.l1Ttl(20.minutes)
                builder.build()
            }

        // schemaVersion vacío.
        cases +=
            rejects {
                val builder = CacheConfig.builder<String, String>()
                builder.schemaVersion("")
                builder.build()
            }

        // maximumEntries y maximumWeight a la vez.
        cases +=
            rejects {
                val builder = CacheConfig.builder<String, String>()
                builder.maximumEntries(10L)
                builder.maximumWeight(10L, Weigher { _, value -> value.length })
                builder.build()
            }

        // Códec con formatId fuera de 0..255.
        cases +=
            rejects {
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
        cases +=
            rejects {
                smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                    heartbeat(JavaDuration.ofSeconds(5), JavaDuration.ofSeconds(6))
                }
            }
        cases +=
            rejects {
                smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                    heartbeat(JavaDuration.ofSeconds(1), JavaDuration.ofSeconds(4))
                    startTimeout(JavaDuration.ofSeconds(4))
                }
            }

        // gapWindow ≤ gapEpisodeWindow. gapEpisodeWindow es derivado (PLAN §8: heartbeatInterval × (1 + HEARTBEAT_JITTER_RATIO),
        // no configurable). §5.6 exige gapWindow > ese valor; aquí gapWindow lo iguala, así que debe rechazarse.
        val gapEpisodeWindowMillis = Math.round(10_000 * (1 + SmartCacheDefaults.HEARTBEAT_JITTER_RATIO))
        cases +=
            rejects {
                smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                    heartbeat(JavaDuration.ofSeconds(10), JavaDuration.ofSeconds(60))
                    gaps(3, JavaDuration.ofMillis(gapEpisodeWindowMillis))
                }
            }

        // Manager: invalidateAllTimeout = 0.
        cases += rejects { smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") { invalidateAllTimeout(JavaDuration.ZERO) } }

        // Cortacircuitos: l2FailuresToOpen = 0 y l2CircuitOpenMax < l2CircuitOpenInitial.
        cases +=
            rejects {
                smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                    circuit(0, JavaDuration.ofSeconds(1), JavaDuration.ofSeconds(2))
                }
            }
        cases +=
            rejects {
                smartCacheManager(RedStubs.l2, RedStubs.bus, "demo") {
                    circuit(3, JavaDuration.ofSeconds(10), JavaDuration.ofSeconds(5))
                }
            }

        // Límites válidos: l1Ttl = l2Ttl y negativeCacheTtl = l2Ttl se aceptan.
        cases +=
            Executable {
                assertDoesNotThrow {
                    val builder = CacheConfig.builder<String, String>()
                    builder.l2Ttl(10.minutes)
                    builder.l1Ttl(10.minutes)
                    builder.build()
                }
            }
        cases +=
            Executable {
                assertDoesNotThrow {
                    val builder = CacheConfig.builder<String, String>()
                    builder.l2Ttl(10.minutes)
                    builder.negativeCacheTtl(10.minutes)
                    builder.build()
                }
            }

        assertAll("AT-C01: un caso por fila", cases)
    }

    /** Un caso que debe lanzar `IllegalArgumentException` con mensaje no vacío y sin el valor centinela del consumidor. */
    private fun rejects(
        sentinel: String? = null,
        block: () -> Unit,
    ) = Executable {
        val message = assertThrows(IllegalArgumentException::class.java, block).message.orEmpty()
        assertTrue(message.isNotBlank(), "el mensaje debe nombrar el parámetro y la regla")
        if (sentinel != null) assertFalse(message.contains(sentinel), "el mensaje no debe repetir valores del consumidor: $message")
    }

    private companion object {
        const val SENTINEL = "SENTINEL-VALUE"
    }
}
