// SPDX-License-Identifier: Apache-2.0
// build-logic: the convention plugin and the repository checks (SPDX headers, CI workflows, hygiene, bytecode level).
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
