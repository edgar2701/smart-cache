// SPDX-License-Identifier: Apache-2.0

plugins {
    id("smartcache.kotlin-library")
    id("smartcache.core-jar-size")
}

dependencies {
    // Runtime del núcleo aprobada en M-2 y ADR-007 (lista cerrada). Lo usa SingleFlight (PLAN §6.3, T-2.3).
    implementation(libs.kotlinx.coroutines.core.jvm) {
        // El BOM es un artefacto solo de metadatos (sin JAR) que llega por el módulo de -jvm. M-2 y ADR-007 cuentan
        // artefactos de runtime; la versión ya la fija el catálogo.
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-bom")
    }

    // Solo test: tiempo virtual con runTest (DM-2, ADR-009). No entra en runtimeClasspath (AT-M01).
    testImplementation(libs.kotlinx.coroutines.test)
    // Las pruebas de core usan InMemoryBusHub de testkit (AT-D09, INV-I5; decisión de PLAN-DEFECT-020); FaultyBus solo lo usa testkit.
    testImplementation(project(":smart-cache-testkit"))
    // El harness de manager (testFixtures, ManagerFixtures.kt; PLAN-DEFECT-028) usa InMemoryL2Store e InMemoryBusHub. Lo comparten
    // test, integrationTest y acceptanceTest, que heredan testFixtures; por eso va en testFixtures y no en un solo source set.
    // Aprobada por el mantenedor el 2026-12-21 (PLAN §15).
    testFixturesImplementation(project(":smart-cache-testkit"))
    // ManagerHarness recibe el TestScope de runTest para usar su dispatcher y su planificador (PLAN §9.4). testFixtures no hereda
    // las dependencias de test; esta línea solo afecta a la compilación de testFixtures y no entra en runtimeClasspath.
    // Aprobada por el mantenedor el 2026-12-21 (PLAN §15).
    testFixturesImplementation(libs.kotlinx.coroutines.test)
}
