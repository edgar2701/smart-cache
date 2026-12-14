// SPDX-License-Identifier: Apache-2.0
// Settings for the smart-cache build. T-0.5 only sets up the wrapper and the
// version catalog; modules come in T-0.6.

rootProject.name = "smart-cache"

pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

// Published modules and the BOM (PLAN §5 and M-6). Each module is a directory of the same name.
include(
    "smart-cache-bom",
    "smart-cache-core",
    "smart-cache-valkey",
    "smart-cache-jackson2",
    "smart-cache-jackson3",
    "smart-cache-kotlinx",
    "smart-cache-compression",
    "smart-cache-opentelemetry",
    "smart-cache-testkit",
)

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}
