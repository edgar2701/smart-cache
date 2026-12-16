// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic.fixtures

import org.junit.jupiter.api.TestInfo

// Fixture de AT-M03: una clase pública anotada con @InternalSmartCacheApi que expone un tipo de terceros. Debe
// excluirse entera. No es código de producto.
@InternalSmartCacheApi
class HiddenClassApi {
    fun leak(info: TestInfo): String = info.displayName
}
