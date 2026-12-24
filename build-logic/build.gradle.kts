// SPDX-License-Identifier: Apache-2.0
// build-logic: the convention plugin and the repository checks (SPDX headers, CI workflows, hygiene, bytecode level).

plugins {
    `kotlin-dsl`
}

repositories {
    gradlePluginPortal()
    mavenCentral()
}

dependencies {
    implementation(libs.kotlin.gradle.plugin)
    testImplementation(libs.junit.jupiter)
    testImplementation(gradleTestKit())
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

// AT-M09 reads the compiled classes of the module (smart-cache/build/classes/kotlin/main). The test compiles what it reads
// itself, so no caller has to remember to run `./gradlew classes` first. The module is a different build (this one
// is only the build logic), hence the call to its wrapper.
val compileModuleForBytecodeTest by tasks.registering(Exec::class) {
    description = "Compiles the module whose bytecode level AT-M09 reads."
    workingDir = rootDir.parentFile
    commandLine("./gradlew", "--quiet", ":smart-cache:classes")
}

tasks.test {
    dependsOn(compileModuleForBytecodeTest)
}
