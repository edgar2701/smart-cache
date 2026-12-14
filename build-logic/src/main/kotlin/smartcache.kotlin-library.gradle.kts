// SPDX-License-Identifier: Apache-2.0
// Convention for every Kotlin JVM module of smart-cache (PLAN T-0.6): JDK 21 toolchain, bytecode
// level from the module property smartcache.jvmRelease (Java 11 by default), explicit API,
// Kotlin 2.3 language and API level (R-28), and reproducible jars. Publication (maven-publish,
// signing) belongs to T-11.1 and is not here.

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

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
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(jvmRelease)
}

tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
