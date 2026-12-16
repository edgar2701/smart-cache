// SPDX-License-Identifier: Apache-2.0

plugins {
    id("smartcache.kotlin-library")
}

dependencies {
    api(project(":smart-cache-core"))

    // Pruebas de contrato (CT-L2, CT-BUS): las fixtures de core y las corrutinas para llamar a L2Store y al bus.
    testImplementation(testFixtures(project(":smart-cache-core")))
    testImplementation(libs.kotlinx.coroutines.core)
}
