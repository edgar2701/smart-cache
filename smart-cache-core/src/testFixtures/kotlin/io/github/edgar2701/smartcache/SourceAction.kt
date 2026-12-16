// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlin.time.Duration

// Anexo A (PLAN §11.2, T-R.1). Acciones que puede devolver FakeSourceOfTruth.find.
public sealed interface SourceAction<out V> {
    public data class Value<V>(
        val v: V,
    ) : SourceAction<V>

    public object Null : SourceAction<Nothing>

    public data class Fail<V>(
        val e: Throwable,
    ) : SourceAction<V>

    public data class Delay<V>(
        val d: Duration,
    ) : SourceAction<V>
}
