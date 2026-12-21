// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlin.coroutines.cancellation.CancellationException

/** Checks that [block] throws `T` and returns the exception. A cancellation that is not a `T` is rethrown as is. */
suspend inline fun <reified T : Throwable> assertThrowsSuspend(noinline block: suspend () -> Unit): T {
    val thrown: Throwable? =
        try {
            block()
            null
        } catch (failure: Throwable) {
            if (failure !is T && failure is CancellationException) throw failure
            failure
        }
    if (thrown == null) throw AssertionError("expected ${T::class.simpleName}, but nothing was thrown")
    if (thrown is T) return thrown
    throw AssertionError("expected ${T::class.simpleName}, but got ${thrown::class.qualifiedName}", thrown)
}
