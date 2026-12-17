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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Function
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import java.time.Duration as JavaDuration

// Fachada Java (ACCEPTANCE-TESTS.md; PLAN-DEFECT-012). Pruebas en rojo. AT-J05 es de T-5.1; AT-J06, AT-J07 y UT-JAVA-FACADE
// son de T-5.5, que sí tiene en su cierre la lectura con loader (T-5.2b) y la escritura (T-5.3). La primera llamada de cada
// prueba es la fábrica `SmartCacheManagers.builder` (TODO("T-2.5")), que ambas tareas tienen en su cierre. Las pruebas usan
// `RedStubs` en lugar de `FakeSmartCache`: la API pública no permite inyectar un `SmartCache` falso, y el adaptador
// que lo permitiría no está en el Anexo A (queda pendiente en PLAN-DEFECT-012): por eso AT-J05 no verifica argumentos contra un
// manager simulado. Los managers usan `RedStubs.loopbackBus()` y se arrancan con `start()` (PLAN §5.6: en NEW las operaciones lanzan).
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

        // Compila con --release 11; devuelve si compiló y los mensajes de error.
        fun compile(
            name: String,
            source: String,
        ): Pair<Boolean, List<String>> {
            val file = Files.writeString(dir.resolve("$name.java"), source)
            val diagnostics = DiagnosticCollector<JavaFileObject>()
            compiler.getStandardFileManager(diagnostics, null, null).use { fileManager ->
                val units = fileManager.getJavaFileObjects(file.toFile())
                val options = listOf("--release", "11", "-classpath", classpath, "-d", out.toString())
                val ok = compiler.getTask(null, fileManager, diagnostics, options, null, units).call()
                val errors = diagnostics.diagnostics.filter { it.kind == javax.tools.Diagnostic.Kind.ERROR }.map { it.getMessage(null) }
                return ok to errors
            }
        }

        val (compiled, errors) = compile("Demo", JAVA_OK)
        assertTrue(compiled, "el código Java debe compilar contra la API pública con --release 11: $errors")
        val bytecode = String(Files.readAllBytes(out.resolve("Demo.class")), Charsets.ISO_8859_1)
        assertFalse(bytecode.contains("kotlin/"), "el bytecode no debe referenciar tipos de Kotlin")
        val (noPrefixCompiled, noPrefixErrors) = compile("NoPrefix", JAVA_NO_PREFIX)
        assertFalse(noPrefixCompiled, "sin keyPrefix no debe compilar (AT-T03)")
        assertTrue(noPrefixErrors.any { it.contains("builder") }, "el error es de la fábrica builder, no de otra cosa: $noPrefixErrors")

        // Ejecución desde Kotlin: la fábrica falla antes de cualquier aserción.
        SmartCacheManagers.builder(RedStubs.l2, RedStubs.bus, "demo")
        // keyPrefix con formato inválido ⇒ IllegalArgumentException (AT-C01).
        assertThrows(IllegalArgumentException::class.java) { SmartCacheManagers.builder(RedStubs.l2, RedStubs.bus, "bad*prefix") }
    }

    @Tag("AT-J06")
    @Tag("RED")
    @Test
    fun AT_J06_putAndInvalidate_returnCompletionStage() {
        // Primera llamada: TODO("T-2.5") de la fábrica de la fachada, fuera de cualquier aserción.
        val manager = SmartCacheManagers.builder(RedStubs.l2, RedStubs.loopbackBus(), "demo").build()
        manager.start().toCompletableFuture().get(5, TimeUnit.SECONDS)
        val cache = manager.cache("users", KeyCodecs.string(), StringCodec())
        cache.put("k", "v").toCompletableFuture().get(1, TimeUnit.SECONDS)
        cache.invalidate("k").toCompletableFuture().get(1, TimeUnit.SECONDS)
        cache.invalidateAll().toCompletableFuture().get(1, TimeUnit.SECONDS)

        // Un error del L2 llega como causa del CompletionStage.
        val failingManager = SmartCacheManagers.builder(RedStubs.failingL2, RedStubs.loopbackBus(), "demo").build()
        failingManager.start().toCompletableFuture().get(5, TimeUnit.SECONDS)
        val failing = failingManager.cache("users", KeyCodecs.string(), StringCodec())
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
        val manager = SmartCacheManagers.builder(RedStubs.l2, RedStubs.loopbackBus(), "demo").build()
        manager.start().toCompletableFuture().get(5, TimeUnit.SECONDS)
        val cache = manager.cache("users", KeyCodecs.string(), StringCodec())
        val loader = CompletableFuture<String?>()
        val loaderCancelled = AtomicBoolean(false)
        loader.whenComplete { _, error -> if (error is CancellationException) loaderCancelled.set(true) }
        val loaderStarted = CountDownLatch(1)

        val first =
            cache.get(
                "k",
                Function {
                    loaderStarted.countDown()
                    loader
                },
            )
        // La carga compartida ya está registrada cuando arranca el loader del primero; solo entonces se une el segundo.
        assertTrue(loaderStarted.await(5, TimeUnit.SECONDS), "el loader del primero debe arrancar")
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
        val manager = SmartCacheManagers.builder(RedStubs.l2, RedStubs.loopbackBus(), "demo").build()
        manager.start().toCompletableFuture().get(5, TimeUnit.SECONDS)
        val config = CacheConfig.builder<String, String>()
        config.loadTimeout(JavaDuration.ofMillis(50))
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
        // La cancelación del loader puede llegar un instante después de que el futuro falle: espera acotada sin sleep.
        val cancelled = CountDownLatch(1)
        loader.whenComplete { _, _ -> cancelled.countDown() }
        assertTrue(cancelled.await(5, TimeUnit.SECONDS), "el loader Java debe completar (cancel) tras el timeout")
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
                    cacheBuilder.l1Ttl(Duration.ofSeconds(5));
                    cacheBuilder.l2Ttl(Duration.ofMinutes(5));
                    cacheBuilder.loadTimeout(Duration.ofSeconds(2));
                    cacheBuilder.negativeCacheTtl(Duration.ofSeconds(30));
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
