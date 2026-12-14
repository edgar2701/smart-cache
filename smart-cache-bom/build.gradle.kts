// SPDX-License-Identifier: Apache-2.0
// BOM of smart-cache (PLAN M-6, AT-M06): constrains every published module to the same version.

plugins {
    `java-platform`
}

dependencies {
    constraints {
        api(project(":smart-cache-core"))
        api(project(":smart-cache-valkey"))
        api(project(":smart-cache-jackson2"))
        api(project(":smart-cache-jackson3"))
        api(project(":smart-cache-kotlinx"))
        api(project(":smart-cache-compression"))
        api(project(":smart-cache-opentelemetry"))
        api(project(":smart-cache-testkit"))
    }
}
