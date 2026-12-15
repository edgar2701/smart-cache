// SPDX-License-Identifier: Apache-2.0
// Convention for every Kotlin JVM module of smart-cache (PLAN T-0.6): JDK 21 toolchain, bytecode
// level from the module property smartcache.jvmRelease (Java 11 by default), explicit API,
// Kotlin 2.3 language and API level (R-28), and reproducible jars. Publication (maven-publish,
// signing) belongs to T-11.1 and is not here.

import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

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

    // ABI validation with the built-in Kotlin support (DM-3). KGP adds checkKotlinAbi to check; the root build
    // takes it out until the API dump exists (T-R.1).
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation {
        enabled.set(true)
    }
}

// Source sets of PLAN T-0.6: testFixtures comes from java-test-fixtures; integrationTest and
// acceptanceTest see the main classes and the test dependencies.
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

// JUnit 5 through the BOM (PLAN T-0.6). The launcher is runtime infrastructure only (PLAN §9.3).
// Precompiled script plugins have no `libs` accessor: the catalog is read from the consuming project.
val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
dependencies {
    testImplementation(platform(catalog.findLibrary("junit-bom").get()))
    testImplementation(catalog.findLibrary("junit-jupiter").get())
    testRuntimeOnly(catalog.findLibrary("junit-platform-launcher").get())

    // kotlin-stdlib follows the Kotlin plugin version (PLAN T-0.6, step 6). It is a constraint, so it adds no
    // artifact today; it keeps transitive requests (kotlinx-coroutines pulls an older stdlib) at 2.3.21.
    constraints {
        implementation("org.jetbrains.kotlin:kotlin-stdlib:${catalog.findVersion("kotlin").get().requiredVersion}")
    }
}

// Test JDK: the toolchain's 21 by default; -PtestJdk=11|17|21 selects another one per task (PLAN T-0.6).
// The agent flag is passed only to JDK 21 or later, where the JVM accepts it.
val testJdk: Int = (findProperty("testJdk") as String?)?.toInt() ?: 21
tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    javaLauncher.set(project.javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(testJdk)) })
    if (testJdk >= 21) jvmArgs("-XX:+EnableDynamicAgentLoading")
}

// Test tasks over the integrationTest and acceptanceTest source sets. Not wired into check: the
// Kover and CI steps decide that later (PLAN T-0.6).
listOf("integrationTest", "acceptanceTest").forEach { name ->
    val set = sourceSets.getByName(name)
    tasks.register<Test>(name) {
        testClassesDirs = set.output.classesDirs
        classpath = set.runtimeClasspath
    }
}

// RED tests (PLAN §9.3). test, integrationTest and acceptanceTest leave out the RED tag, so a red test never
// reaches build. Each source set also gets a *Red task that runs only the RED tag and never fails the build:
// verifyRedIsRed (root project) reads their reports.
tasks.withType<Test>().matching { !it.name.endsWith("Red") }.configureEach {
    useJUnitPlatform { excludeTags("RED") }
}
listOf("test", "integrationTest", "acceptanceTest").forEach { name ->
    val set = sourceSets.getByName(name)
    tasks.register<Test>("${name}Red") {
        group = "verification"
        description = "Ejecuta las pruebas RED de $name (PLAN §9.3)."
        testClassesDirs = set.output.classesDirs
        classpath = set.runtimeClasspath
        useJUnitPlatform { includeTags("RED") }
        ignoreFailures = true
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(jvmRelease)
}

tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
