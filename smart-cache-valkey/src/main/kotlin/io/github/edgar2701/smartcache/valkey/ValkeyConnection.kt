// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import glide.api.BaseClient
import io.github.edgar2701.smartcache.api.PubSubManagerConfig
import io.github.edgar2701.smartcache.api.SmartCacheManager
import io.github.edgar2701.smartcache.spi.InvalidationBus
import io.github.edgar2701.smartcache.spi.L2Store
import java.time.Duration

// Conexión Valkey (PLAN §5.6, Anexo A; ADR-030, DM-20, DM-44). Esqueleto de T-R.1: los cuerpos son T-6.4.

/** Conexión a Valkey. Su configuración segura por defecto se completa en T-6.4 (TLS y credenciales obligatorias). */
public class ValkeyConnection : AutoCloseable {
    public companion object {
        /** Interno (DM-44): la configuración pública es el archivo. T-6.4. */
        @JvmStatic
        internal fun builder(): Builder = TODO("T-6.4")

        /** Clientes del consumidor: TLS, ACL y rotación son responsabilidad suya. No se cierran. T-6.4. */
        @JvmStatic
        public fun fromClients(
            commandClient: BaseClient,
            subscriberClient: BaseClient,
        ): ValkeyConnection = TODO("T-6.4")
    }

    public class Builder {
        public fun mode(mode: ValkeyMode): Builder = TODO("T-6.4")

        public fun addresses(vararg nodes: HostAndPort): Builder = TODO("T-6.4")

        public fun credentials(
            username: String,
            password: CharArray,
        ): Builder = TODO("T-6.4")

        public fun requestTimeout(timeout: Duration): Builder = TODO("T-6.4")

        /**
         * Interno: la vía pública es `valkey.insecureForLocalDevelopment=true` en el archivo (DM-44; PLAN §5.6 lo marca
         * como interno aunque su firma figure como `public`).
         */
        internal fun insecureForLocalDevelopment(): Builder = TODO("T-6.4")

        public fun build(): ValkeyConnection = TODO("T-6.4")
    }

    /** Solo para conexiones creadas con `builder()`; lanza `IllegalStateException` en las de `fromClients`. T-6.4. */
    public fun refreshClientPassword(newPassword: CharArray): Unit = TODO("T-6.4")

    public fun l2Store(): L2Store = TODO("T-6.4")

    public fun invalidationBus(): InvalidationBus = TODO("T-6.4")

    override fun close(): Unit = TODO("T-6.4")
}

/** Valkey desde una conexión ya construida (ADR-030). Registra la conexión para cerrarla con el manager. T-6.4. */
public fun smartCacheManager(
    connection: ValkeyConnection,
    keyPrefix: String,
    configure: PubSubManagerConfig.Builder.() -> Unit = {},
): SmartCacheManager = TODO("T-6.4")
