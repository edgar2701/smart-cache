// SPDX-License-Identifier: Apache-2.0
// Settings for the smart-cache build: a single module (PLAN §4, decision C).

rootProject.name = "smart-cache"

pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

include("smart-cache")

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}
