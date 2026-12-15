// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

// Reglas de modularidad del núcleo (PLAN M-2, M-7, M-8, M-9; ADR-007; T-0.8a). Son funciones puras: las pruebas
// de build-logic las llaman con las coordenadas del runtimeClasspath o con los bytes de los .class del núcleo.

object ModularityRules {

    /**
     * Lista cerrada de coordenadas group:name del runtimeClasspath del núcleo (PLAN M-2). Las transitivas de
     * Caffeine se midieron en sus POM oficiales (caffeine 3.3.1: jspecify y error_prone_annotations). Ver ADR-007.
     */
    val ALLOWED_CORE_TRANSITIVE_COORDINATES: Set<String> = setOf(
        "org.jetbrains.kotlin:kotlin-stdlib",
        "org.jetbrains:annotations",
        "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm",
        "com.github.ben-manes.caffeine:caffeine",
        "org.slf4j:slf4j-api",
        "org.jspecify:jspecify",
        "com.google.errorprone:error_prone_annotations",
    )

    /** Paquetes de frameworks que el núcleo no debe referenciar (AT-M04). */
    val FRAMEWORK_PACKAGES: List<String> = listOf("io/vertx", "io/ktor", "org/springframework")

    /** Marcas de Glide y de Valkey que el núcleo no debe referenciar (AT-M07, M-7). */
    val GLIDE_MARKERS: List<String> = listOf("glide/", "io/valkey")

    /** Serialización de terceros que el núcleo no debe referenciar (AT-M11, M-8). */
    val SERIALIZATION_PACKAGES: List<String> = listOf("kotlinx/serialization", "com/google/protobuf")

    /** Coordenadas del classpath de runtime del núcleo que no están en la lista cerrada (AT-M01). */
    fun coreClasspathViolations(coordinates: Collection<String>): List<String> =
        coordinates.distinct().sorted()
            .filter { it !in ALLOWED_CORE_TRANSITIVE_COORDINATES }
            .map { "coordenada fuera de la lista cerrada del núcleo: $it" }

    /**
     * Patrones prohibidos que aparecen en los bytes de un .class, con el nombre del archivo que los contiene.
     * Los nombres de clase de la constant pool son ASCII, así que la lectura ISO-8859-1 basta.
     */
    fun forbiddenReferences(classes: Map<String, ByteArray>, forbidden: List<String>): List<String> =
        classes.entries.sortedBy { it.key }.flatMap { (name, bytes) ->
            val text = String(bytes, Charsets.ISO_8859_1)
            forbidden.filter { text.contains(it) }.map { "$name referencia $it" }
        }
}
