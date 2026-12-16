// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.RandomSource
import kotlin.random.Random

// Anexo A (PLAN §11.2, T-R.1). Fuente de aleatoriedad determinista para pruebas.
@OptIn(InternalSmartCacheApi::class)
public class SeededRandomSource(seed: Long) : RandomSource {
    private val random = Random(seed)

    public override fun nextSymmetric(ratio: Double): Double =
        random.nextDouble() * 2.0 * ratio - ratio
}
