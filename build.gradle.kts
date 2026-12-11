// SPDX-License-Identifier: Apache-2.0
// Root build for T-0.5. Plugin versions come only from gradle/libs.versions.toml.
// Kotlin language and API level 2.3 (R-28). Modules and convention plugins arrive in T-0.6.

import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.kover) apply false
    alias(libs.plugins.cyclonedx) apply false
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        languageVersion.set(KotlinVersion.KOTLIN_2_3)
        apiVersion.set(KotlinVersion.KOTLIN_2_3)
    }
}
