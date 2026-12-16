// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic.fixtures.internal

import org.junit.jupiter.api.TestInfo

// Fixture de AT-M03: una clase en un paquete ..internal.. que expone un tipo de terceros. publicClassTypes debe
// excluirla por el paquete, no por su visibilidad. No es código de producto.
class InternalLeaky {
    fun leak(info: TestInfo): String = info.displayName
}
