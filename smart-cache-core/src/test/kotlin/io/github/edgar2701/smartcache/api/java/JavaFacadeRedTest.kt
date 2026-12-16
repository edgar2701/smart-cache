// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api.java

import io.github.edgar2701.smartcache.RedStubs
import io.github.edgar2701.smartcache.api.CacheConfig
import io.github.edgar2701.smartcache.api.KeyCodecs
import io.github.edgar2701.smartcache.api.LoaderTimeoutException
import io.github.edgar2701.smartcache.api.StringCodec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Function
import javax.tools.ToolProvider
import kotlin.time.Duration.Companion.milliseconds
import java.time.Duration as JavaDuration

// Fachada Java (ACCEPTANCE-TESTS.md; PLAN T-5.1, PLAN-DEFECT-012). Pruebas en rojo. La primera llamada de cada prueba es
// la fábrica `SmartCacheManagers.builder` (TODO("T-2.5")), que T-5.1 tiene en su cierre de Depende. Las pruebas usan
// `RedStubs` en lugar de `FakeSmartCache`: la API pública no permite inyectar un `SmartCache` falso, y el adaptador
// que lo permitiría no está en el Anexo A (queda pendiente en PLAN-DEFECT-012).
@Suppress("ktlint:standard:function-naming")
class JavaFacadeRedTest {
    @Tag("AT-J05")
    @Tag("RED")
    @Test
    fun AT_J05_builders_requireNoKotlinTypes() {
        val dir = Files.createTempDirectory("at-j05")
        val out = Files.createDirectories(dir.resolve("out"))
        val compiler = ToolProvider.getSystemJavaCompiler() ?: throw IllegalStateException("se requiere un JDK")
        // Classpath sin kotlin-stdlib: el código Java no debe necesitarla.
        val classpath =
            System
                .getProperty("java.class.path")
                .split(File.pathSeparator)
                .filterNot { it.contains("kotlin-stdlib") }
                .joinToString(File.pathSeparator)

        fun compile(
            name: String,
            source: String,
        ): Int {
            val file = Files.writeString(dir.resolve("$name.java"), source)
            return compiler.run(null, null, null, "-classpath", classpath, "-d", out.toString(), file.toString())
        }

        assertEquals(0, compile("Demo", JAVA_OK), "el código Java debe compilar contra la API pública")
        val bytecode = String(Files.readAllBytes(out.resolve("Demo.class")), Charsets.ISO_8859_1)
        assertFalse(bytecode.contains("kotlin/"), "el bytecode no debe referenciar tipos de Kotlin")
        assertTrue(compile("NoPrefix", JAVA_NO_PREFIX) != 0, "sin keyPrefix no debe compilar (AT-T03)")

        // Ejecución desde Kotlin: la fábrica falla antes de cualquier aserción.
        SmartCacheManagers.builder(RedStubs.l2, RedStubs.bus, "demo")
    }

    @Tag("AT-J06")
    @Tag("RED")
    @Test
    fun AT_J06_putAndInvalidate_returnCompletionStage() {
        // Primera llamada: TODO("T-2.5") de la fábrica de la fachada, fuera de cualquier aserción.
        val manager = SmartCacheManagers.builder(RedStubs.l2, RedStubs.bus, "demo").build()
        val cache = manager.cache("users", KeyCodecs.string(), StringCodec())
        cache.put("k", "v").toCompletableFuture().get(1, TimeUnit.SECONDS)
        cache.invalidate("k").toCompletableFuture().get(1, TimeUnit.SECONDS)
        cache.invalidateAll().toCompletableFuture().get(1, TimeUnit.SECONDS)

        // Un error del L2 llega como causa del CompletionStage.
        val failing =
            SmartCacheManagers
                .builder(RedStubs.failingL2, RedStubs.bus, "demo")
                .build()
                .cache("users", KeyCodecs.string(), StringCodec())
        val error =
            assertThrows(ExecutionException::class.java) {
                failing.put("k", "v").toCompletableFuture().get(1, TimeUnit.SECONDS)
            }
        assertTrue(error.cause != null, "el error debe propagarse como causa")
    }

    @Tag("AT-J07")
    @Tag("RED")
    @Test
    fun AT_J07_cancelReturnedFuture_doesNotCancelSharedLoad() {
        val manager = SmartCacheManagers.builder(RedStubs.l2, RedStubs.bus, "demo").build()
        val cache = manager.cache("users", KeyCodecs.string(), StringCodec())
        val loader = CompletableFuture<String?>()
        val loaderCancelled = AtomicBoolean(false)
        loader.whenComplete { _, error -> if (error is CancellationException) loaderCancelled.set(true) }

        val first = cache.get("k", Function { loader })
        val second = cache.get("k", Function { CompletableFuture.completedFuture<String?>("otra carga") })
        first.toCompletableFuture().cancel(true)
        loader.complete("v")

        assertEquals("v", second.toCompletableFuture().get(1, TimeUnit.SECONDS))
        assertFalse(loaderCancelled.get(), "cancelar el futuro devuelto no debe cancelar la carga compartida")
    }

    @Tag("UT-JAVA-FACADE")
    @Tag("RED")
    @Test
    fun UT_JAVA_FACADE_adaptsSuspendToCompletionStage_andCancelsLoaderOnTimeout() {
        val manager = SmartCacheManagers.builder(RedStubs.l2, RedStubs.bus, "demo").build()
        val config = CacheConfig.builder<String, String>()
        config.loadTimeout(50.milliseconds)
        val cache = manager.cache("users", KeyCodecs.string(), StringCodec(), config.build())

        // El loader Java nunca completa: al vencer loadTimeout, el CompletionStage falla con LoaderTimeoutException
        // y el CompletableFuture del loader recibe cancel.
        val loader = CompletableFuture<String?>()
        val result = cache.get("k", Function { loader })
        val error =
            assertThrows(ExecutionException::class.java) {
                result.toCompletableFuture().get(5, TimeUnit.SECONDS)
            }
        assertTrue(error.cause is LoaderTimeoutException, "causa: ${error.cause}")
        assertTrue(loader.isCancelled, "el loader Java debe recibir cancel")

        // Sobrecarga java.time.Duration de la fachada.
        cache.put("k2", "v2", JavaDuration.ofSeconds(5)).toCompletableFuture().get(1, TimeUnit.SECONDS)
    }

    companion object {
        private val JAVA_OK =
            """
            import io.github.edgar2701.smartcache.api.CacheConfig;
            import io.github.edgar2701.smartcache.api.CacheProfile;
            import io.github.edgar2701.smartcache.api.java.AsyncSmartCacheManager;
            import io.github.edgar2701.smartcache.api.java.SmartCacheManagers;
            import io.github.edgar2701.smartcache.spi.InvalidationBus;
            import io.github.edgar2701.smartcache.spi.L2Store;
            import java.time.Duration;

            public class Demo {
                public static AsyncSmartCacheManager create(L2Store l2, InvalidationBus bus) {
                    CacheConfig.Builder<String, String> cacheBuilder = CacheConfig.builder();
                    cacheBuilder.profile(CacheProfile.BALANCED);
                    cacheBuilder.minCompressionSizeBytes(1024);
                    return SmartCacheManagers.builder(l2, bus, "demo")
                        .configure(c -> c.heartbeat(Duration.ofSeconds(5), Duration.ofSeconds(20)))
                        .build();
                }
            }
            """.trimIndent()

        private val JAVA_NO_PREFIX =
            """
            import io.github.edgar2701.smartcache.api.java.SmartCacheManagers;
            import io.github.edgar2701.smartcache.spi.InvalidationBus;
            import io.github.edgar2701.smartcache.spi.L2Store;

            public class NoPrefix {
                static void create(L2Store l2, InvalidationBus bus) {
                    SmartCacheManagers.builder(l2, bus);
                }
            }
            """.trimIndent()
    }
}
