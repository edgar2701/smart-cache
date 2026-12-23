// SPDX-License-Identifier: Apache-2.0
// A Java application, without the Kotlin plugin, whose only dependency is the library.

plugins {
    application
}

val libraryGroup = providers.fileContents(rootProject.layout.projectDirectory.file("../../gradle.properties"))
    .asText.get().lines().single { it.startsWith("smartcache.group=") }.substringAfter('=')

dependencies {
    implementation("$libraryGroup:smart-cache:${providers.gradleProperty("consumer.version").get()}")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(11)
}

application {
    mainClass.set("consumer.JavaConsumer")
}
