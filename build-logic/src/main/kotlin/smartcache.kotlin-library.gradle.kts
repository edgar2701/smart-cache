// SPDX-License-Identifier: Apache-2.0
// Convention for the Kotlin JVM module of smart-cache: JDK 21 toolchain, bytecode level from the property
// smartcache.jvmRelease (Java 11 by default), explicit API, Kotlin 2.3 language and API level, ABI validation
// in check, and reproducible jars. Publication (maven-publish, signing) is not here.

import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    id("org.jetbrains.kotlin.jvm")
}

val jvmRelease: Int = (findProperty("smartcache.jvmRelease") as String?)?.toInt() ?: 11

kotlin {
    jvmToolchain(21)
    explicitApi()
    compilerOptions {
        jvmTarget.set(JvmTarget.fromTarget(jvmRelease.toString()))
        languageVersion.set(KotlinVersion.KOTLIN_2_3)
        apiVersion.set(KotlinVersion.KOTLIN_2_3)
        freeCompilerArgs.addAll("-Xjdk-release=$jvmRelease", "-jvm-default=enable")
    }

    // ABI validation with the built-in Kotlin support. KGP adds checkKotlinAbi to check.
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {
        enabled.set(true)
    }
}

// JUnit 5 through the BOM. The launcher is runtime infrastructure only.
// Precompiled script plugins have no `libs` accessor: the catalog is read from the consuming project.
val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
dependencies {
    testImplementation(platform(catalog.findLibrary("junit-bom").get()))
    testImplementation(catalog.findLibrary("junit-jupiter").get())
    testRuntimeOnly(catalog.findLibrary("junit-platform-launcher").get())

    // kotlin-stdlib follows the Kotlin plugin version. It is a constraint, so it adds no artifact; it keeps
    // transitive requests (kotlinx-coroutines pulls an older stdlib) at the plugin version.
    constraints {
        implementation("org.jetbrains.kotlin:kotlin-stdlib:${catalog.findVersion("kotlin").get().requiredVersion}")
    }
}

// Test JDK: the toolchain's 21 by default; -PtestJdk=11|17|21 selects another one per task.
val testJdk: Int = (findProperty("testJdk") as String?)?.toInt() ?: 21
tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    javaLauncher.set(project.javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(testJdk)) })
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(jvmRelease)
}

tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
