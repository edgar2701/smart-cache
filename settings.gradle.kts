// SPDX-License-Identifier: Apache-2.0
// Settings for the smart-cache build. T-0.5 only sets up the wrapper and the
// version catalog; modules come in T-0.6.

rootProject.name = "smart-cache"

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
}
