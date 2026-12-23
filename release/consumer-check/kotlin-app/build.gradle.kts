// SPDX-License-Identifier: Apache-2.0
// A Kotlin application with the dependencies of the README and nothing else.

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

val libraryGroup = providers.fileContents(rootProject.layout.projectDirectory.file("../../gradle.properties"))
    .asText.get().lines().single { it.startsWith("smartcache.group=") }.substringAfter('=')

dependencies {
    implementation("$libraryGroup:smart-cache:${providers.gradleProperty("consumer.version").get()}")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:${libs.versions.kotlinx.coroutines.get()}")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:${libs.versions.kotlinx.serialization.get()}")
}

// The library is Java 11 bytecode: resolution fails if its metadata asks for more.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}
java {
    targetCompatibility = JavaVersion.VERSION_11
}

application {
    mainClass.set("consumer.KotlinConsumerKt")
}
