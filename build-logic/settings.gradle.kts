// SPDX-License-Identifier: Apache-2.0
// build-logic: convention plugins and the repository checks of AT-M (PLAN T-0.6).
// It reads the version catalog of the root build; it has no versions of its own.

rootProject.name = "build-logic"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}
