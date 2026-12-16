// SPDX-License-Identifier: Apache-2.0


plugins {
    id("smartcache.kotlin-library")
}

dependencies {
    api(project(":smart-cache-core"))
    api(libs.valkey.glide)
}
