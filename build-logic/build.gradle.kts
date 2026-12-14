// SPDX-License-Identifier: Apache-2.0
// build-logic: convention plugins and the repository checks of AT-M (PLAN T-0.6).

plugins {
    `kotlin-dsl`
}

repositories {
    gradlePluginPortal()
    mavenCentral()
}

dependencies {
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
