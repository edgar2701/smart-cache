// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

// Anexo A (PLAN §11.2). Fuente de verdad falsa para pruebas del loader. Los cuerpos son TODO("T-5.2b") (PLAN-DEFECT-010):
// el comportamiento (incluido `Delay`) no está definido en el plan y no se inventa.
public class FakeSourceOfTruth<K, V> {
    public val invocations: Map<K, Int>
        get() = TODO("T-5.2b")

    public suspend fun find(key: K): V? = TODO("T-5.2b")

    public fun respond(
        key: K,
        action: SourceAction<V>,
    ): Unit = TODO("T-5.2b")
}
