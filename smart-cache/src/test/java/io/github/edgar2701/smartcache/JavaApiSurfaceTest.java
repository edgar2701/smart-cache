// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What Java can see of the Kotlin types: what is `@JvmSynthetic` is not visible to the Java compiler. */
final class JavaApiSurfaceTest {
    @Test
    void cacheOptionsBuilderShowsJavaOnlyMaxEntries() {
        List<String> visible = new ArrayList<>();
        for (Method method : CacheOptionsBuilder.class.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers()) && !method.isSynthetic()) {
                visible.add(method.getName());
            }
        }
        visible.sort(null);
        assertEquals(List.of("getMaxEntries", "setMaxEntries"), visible, "Java cannot use the Kotlin Duration of the builder");
    }

    @Test
    void cacheOptionsHasNoVisibleConstructor() {
        for (Constructor<?> constructor : CacheOptions.class.getDeclaredConstructors()) {
            assertTrue(!Modifier.isPublic(constructor.getModifiers()) || constructor.isSynthetic(), constructor.toString());
        }
    }

    /** The settings are `internal`: their getters, the password among them, must not be callable from Java. */
    @Test
    void valkeyConfigShowsJavaNoGetter() {
        List<String> visible = new ArrayList<>();
        for (Method method : ValkeyConfig.class.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers()) && !method.isSynthetic()) {
                visible.add(method.getName());
            }
        }
        visible.sort(null);
        assertEquals(
                List.of(
                        "fromUrl",
                        "host",
                        "toString",
                        "withClientCertificate",
                        "withCluster",
                        "withCredentials",
                        "withPassword",
                        "withPort",
                        "withRequestTimeout",
                        "withTls",
                        "withTrustedCertificates"),
                visible);
    }

    @Test
    void theUrlFactoryAndTheClientLogAreStatic() throws Exception {
        Method fromUrl = ValkeyConfig.class.getMethod("fromUrl", String.class);
        assertTrue(Modifier.isStatic(fromUrl.getModifiers()), fromUrl.toString());
        assertEquals(ValkeyConfig.class, fromUrl.getReturnType());

        for (Class<?>[] parameters : List.of(
                new Class<?>[] {System.Logger.Level.class}, new Class<?>[] {System.Logger.Level.class, String.class})) {
            Method log = SmartCaches.class.getMethod("setValkeyClientLog", parameters);
            assertTrue(Modifier.isStatic(log.getModifiers()), log.toString());
            assertEquals(void.class, log.getReturnType());
        }
    }

    @Test
    void createCacheIsNotVisibleFromJava() {
        for (Method method : SmartCaches.class.getDeclaredMethods()) {
            if (method.getName().equals("createCache")) {
                assertTrue(method.isSynthetic(), "createCache exposes KType and Kotlin function types");
            }
        }
    }

    @Test
    void theFactoriesAreStaticWithAndWithoutAListener() throws Exception {
        for (String name : List.of("remote", "tiered")) {
            for (Class<?>[] parameters : List.of(
                    new Class<?>[] {ValkeyConfig.class, String.class},
                    new Class<?>[] {ValkeyConfig.class, String.class, SmartCacheListener.class})) {
                Method factory = SmartCaches.class.getMethod(name, parameters);
                assertTrue(Modifier.isStatic(factory.getModifiers()), factory.toString());
                assertEquals(SmartCaches.class, factory.getReturnType());
            }
        }
    }

    @Test
    void refusedChangesEventShowsJavaItsGetters() {
        List<String> visible = new ArrayList<>();
        for (Method method : RefusedChangesEvent.class.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers()) && !method.isSynthetic()) {
                visible.add(method.getName());
            }
        }
        visible.sort(null);
        assertEquals(
                List.of(
                        "getCacheName",
                        "getDeleted",
                        "getExpired",
                        "getReason",
                        "getRefused",
                        "getUntracked",
                        "getWaiting"),
                visible);
    }

    @Test
    void everyFunctionOfTheListenerHasADefaultInJava() throws Exception {
        assertTrue(SmartCacheListener.class.getMethod("onRefusedChanges", RefusedChangesEvent.class).isDefault());
        assertTrue(SmartCacheListener.class.getMethod("onOutageStarted", OutageStartedEvent.class).isDefault());
        assertTrue(SmartCacheListener.class.getMethod("onOutageEnded", OutageEndedEvent.class).isDefault());
    }
}
