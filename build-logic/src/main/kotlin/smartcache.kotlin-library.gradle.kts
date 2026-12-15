// SPDX-License-Identifier: Apache-2.0
// Convention for every Kotlin JVM module of smart-cache (PLAN T-0.6): JDK 21 toolchain, bytecode
// level from the module property smartcache.jvmRelease (Java 11 by default), explicit API,
// Kotlin 2.3 language and API level (R-28), and reproducible jars. Publication (maven-publish,
// signing) belongs to T-11.1 and is not here.

import org.gradle.api.tasks.SourceSetContainer
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("java-test-fixtures")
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

// Source sets of PLAN T-0.6: testFixtures comes from java-test-fixtures; integrationTest and
// acceptanceTest see the main classes and the test dependencies. Their test tasks come in later steps.
val sourceSets = extensions.getByType<SourceSetContainer>()
val mainOutput = sourceSets.getByName("main").output
listOf("integrationTest", "acceptanceTest").forEach { name ->
    sourceSets.create(name) {
        compileClasspath += mainOutput
        runtimeClasspath += mainOutput
    }
    configurations.getByName("${name}Implementation").extendsFrom(configurations.getByName("testImplementation"))
    configurations.getByName("${name}RuntimeOnly").extendsFrom(configurations.getByName("testRuntimeOnly"))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(jvmRelease)
}

tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
