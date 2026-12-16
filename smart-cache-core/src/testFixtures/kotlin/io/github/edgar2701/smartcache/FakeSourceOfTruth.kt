// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

// Anexo A (PLAN §11.2, T-R.1). Fuente de verdad falsa para pruebas del loader.
public class FakeSourceOfTruth<K, V> {
    private val responses = mutableMapOf<K, SourceAction<V>>()
    public val invocations: MutableMap<K, Int> = mutableMapOf()

    public suspend fun find(key: K): V? {
        invocations[key] = (invocations[key] ?: 0) + 1
        return when (val action = responses[key]) {
            is SourceAction.Value<V> -> action.v
            is SourceAction.Null -> null
            is SourceAction.Fail<V> -> throw action.e
            is SourceAction.Delay<V> -> null
            else -> null
        }
    }

    public fun respond(key: K, action: SourceAction<V>) {
        responses[key] = action
    }
}
