// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic.fixtures

import org.junit.jupiter.api.TestInfo

// Fixture negativo de AT-M03 (docs/plan/ACCEPTANCE-TESTS.md, §7): una clase pública que expone en su firma un tipo
// de terceros (TestInfo, de JUnit). La comprobación de API pública debe reportarlo. No es código de producto.
class LeakyApi {
    fun leak(info: TestInfo): String = info.displayName
}
