// SPDX-License-Identifier: Apache-2.0

plugins {
    id("smartcache.kotlin-library")
}

// The library is provided by the consumer (PLAN M-3, D-24): compileOnly here, and visible to tests.
dependencies {
    compileOnly(libs.opentelemetry.api)
    testImplementation(libs.opentelemetry.api)
}
