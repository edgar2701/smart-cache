// SPDX-License-Identifier: Apache-2.0
// Root build. Plugin versions come only from gradle/libs.versions.toml.
// Kotlin language and API level 2.3.

import kotlinx.kover.gradle.plugin.dsl.KoverProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.spotless)
    alias(libs.plugins.kover) apply false
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        languageVersion.set(KotlinVersion.KOTLIN_2_3)
        apiVersion.set(KotlinVersion.KOTLIN_2_3)
    }
}

// Formatting: Spotless with ktlint, the version from the catalog. Covers the module sources and the Gradle
// scripts of the root and the module. build-logic is a build of its own and is not covered here.
spotless {
    val ktlintVersion = libs.versions.ktlint.get()
    kotlin {
        target("smart-cache/src/**/*.kt")
        ktlint(ktlintVersion)
    }
    kotlinGradle {
        target("*.gradle.kts", "smart-cache/*.gradle.kts")
        ktlint(ktlintVersion)
    }
}

// The format check is part of the root check. Spotless does not add it to check by itself here.
tasks.named("check") {
    dependsOn("spotlessCheck")
}

// Coverage wiring: Kover on the module that applies the Kotlin library convention. Only the wiring, no
// thresholds: Kover 0.9 adds koverVerify to check by default, and it is switched off here.
val koverPluginId: String =
    libs.plugins.kover
        .get()
        .pluginId
subprojects {
    plugins.withId("smartcache.kotlin-library") {
        apply(plugin = koverPluginId)
        extensions.configure<KoverProjectExtension> {
            reports {
                total {
                    verify {
                        onCheck.set(false)
                    }
                }
            }
        }
    }
}
