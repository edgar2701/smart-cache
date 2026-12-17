// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.spi.InvalidationBus
import io.github.edgar2701.smartcache.spi.L2Store
import kotlin.coroutines.cancellation.CancellationException

// Anexo A (PLAN §11.2). Ayudas de prueba y contratos abstractos de L2 y de bus (CT-L2-01…07, CT-BUS-01…05; §10).
// Los casos de contrato viven en las pruebas de testkit que extienden estas clases (PLAN-DEFECT-009).

/** Comprueba que [block] lanza `T` y devuelve la excepción (PLAN-DEFECT-010: implementada en T-R.2a). */
public suspend inline fun <reified T : Throwable> assertThrowsSuspend(noinline block: suspend () -> Unit): T {
    val thrown: Throwable? =
        try {
            block()
            null
        } catch (failure: Throwable) {
            // Un TODO sin implementar o una cancelación no son «la excepción esperada»: se propagan tal cual (§9.3).
            if (failure !is T && (failure is NotImplementedError || failure is CancellationException)) throw failure
            failure
        }
    if (thrown == null) throw AssertionError("expected ${T::class.simpleName}, but nothing was thrown")
    if (thrown is T) return thrown
    throw AssertionError("expected ${T::class.simpleName}, but got ${thrown::class.qualifiedName}", thrown)
}

/** Contrato de cualquier `L2Store` (T-3.2). Cada implementación lo extiende y provee su instancia. */
public abstract class L2StoreContract {
    public abstract fun newStore(): L2Store
}

/** Contrato de cualquier `InvalidationBus` (T-3.2). Cada implementación lo extiende y provee su instancia. */
public abstract class BusContract {
    public abstract fun newBus(): InvalidationBus
}
