// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic.fixtures

import org.junit.jupiter.api.TestInfo

// Fixture de AT-M03: un miembro público anotado con @InternalSmartCacheApi que expone un tipo de terceros.
// La comprobación debe excluirlo; el miembro visible sigue contando. No es código de producto.
class HiddenMemberApi {
    @InternalSmartCacheApi
    fun hidden(info: TestInfo): String = info.displayName

    fun visible(text: String): String = text
}
