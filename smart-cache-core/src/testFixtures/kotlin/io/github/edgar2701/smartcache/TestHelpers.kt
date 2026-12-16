// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.spi.InvalidationBus
import io.github.edgar2701.smartcache.spi.L2Store

// Anexo A (PLAN §11.2, T-R.1). Ayudas de prueba y contratos abstractos de L2 y de bus (CT-L2-01…07, CT-BUS-01…05; §10).
// Stubs en T-R.1: la firma es la del anexo; los casos de contrato se escriben en T-3.2.

/** Comprueba que [block] lanza `T` y devuelve la excepción. Stub en T-R.1 (Anexo A). */
public suspend inline fun <reified T : Throwable> assertThrowsSuspend(noinline block: suspend () -> Unit): T =
    TODO("T-R.1")

/** Contrato de cualquier `L2Store` (T-3.2). Cada implementación lo extiende y provee su instancia. */
public abstract class L2StoreContract {
    public abstract fun newStore(): L2Store
}

/** Contrato de cualquier `InvalidationBus` (T-3.2). Cada implementación lo extiende y provee su instancia. */
public abstract class BusContract {
    public abstract fun newBus(): InvalidationBus
}
