// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.MonotonicClock
import io.github.edgar2701.smartcache.internal.WallClock
import kotlin.time.Duration

// Anexo A (PLAN §11.2, T-R.2b; PLAN-DEFECT-017). Reloj virtual para las pruebas de Fase 4: el instante solo cambia con advance().
// Un único acumulador de nanosegundos alimenta los dos relojes, así que el de pared no diverge con avances sub-milisegundo.
@OptIn(InternalSmartCacheApi::class)
public class VirtualClock(
    private val baseEpochMillis: Long = 1_700_000_000_000L,
) : MonotonicClock,
    WallClock {
    private var nanos: Long = 0L

    public override fun nowNanos(): Long = nanos

    public override fun nowEpochMillis(): Long = baseEpochMillis + nanos / 1_000_000L

    public fun advance(duration: Duration) {
        require(duration.isFinite()) { "advance necesita una duración finita: $duration" }
        nanos += duration.inWholeNanoseconds
    }
}
