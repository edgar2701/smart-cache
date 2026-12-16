// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

// Anexo A (PLAN §11.2, T-R.1). Fuente de verdad falsa para pruebas del loader. Es un stub en T-R.1: las firmas son las
// del anexo y los cuerpos son TODO; el comportamiento (incluido `Delay`) no está definido en el plan y no se inventa.
public class FakeSourceOfTruth<K, V> {
    public val invocations: Map<K, Int>
        get() = TODO("T-R.1")

    public suspend fun find(key: K): V? = TODO("T-R.1")

    public fun respond(
        key: K,
        action: SourceAction<V>,
    ): Unit = TODO("T-R.1")
}
