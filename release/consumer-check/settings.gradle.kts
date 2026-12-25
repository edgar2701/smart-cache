// SPDX-License-Identifier: Apache-2.0
// A project that uses the published library as any application would. It is a build of its own: the build of the
// library does not include it. Run it with run.sh.

rootProject.name = "consumer-check"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

// "central", or the directory of a local Maven repository.
val repository = providers.gradleProperty("consumer.repository").get()
// true: read only the POM, as Maven does, and ignore the Gradle module metadata.
val pomOnly = providers.gradleProperty("consumer.pomOnly").orNull.toBoolean()

val libraryGroup =
    file("../../gradle.properties")
        .readLines()
        .single { it.startsWith("smartcache.group=") }
        .substringAfter('=')

dependencyResolutionManagement {
    repositories {
        fun MavenArtifactRepository.sources() {
            if (pomOnly) {
                metadataSources {
                    mavenPom()
                    artifact()
                    ignoreGradleMetadataRedirection()
                }
            }
        }
        // The library comes only from the repository under test; everything else, from Maven Central.
        exclusiveContent {
            forRepository {
                if (repository == "central") {
                    maven {
                        name = "centralUnderTest"
                        url = mavenCentral().url
                        sources()
                    }
                } else {
                    maven {
                        name = "underTest"
                        url = uri(file(repository))
                        sources()
                    }
                }
            }
            filter { includeGroup(libraryGroup) }
        }
        mavenCentral()
    }
    // The versions of the build of the library, which are the ones its README asks for; consumer.kotlin replaces the one of
    // Kotlin, to use the library with an older compiler.
    versionCatalogs {
        create("libs") {
            from(files("../../gradle/libs.versions.toml"))
            providers.gradleProperty("consumer.kotlin").orNull?.let { version("kotlin", it) }
        }
    }
}

include("kotlin-app", "java-app")
