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

    /**
     * Límite de prueba del mecanismo de verifyCoreJarSize (AT-M08). El límite real, CORE_JAR_MAX_BYTES, se fija en
     * T-9.5 a partir del tamaño medido.
     */
    const val CORE_JAR_MAX_BYTES_MECHANISM_TEST: Long = 1_048_576L

    /** Mensaje si el JAR pesa más que el límite, o null si cabe (AT-M08). */
    fun jarSizeViolation(jarName: String, size: Long, max: Long): String? =
        if (size > max) "$jarName pesa $size bytes; el límite es $max" else null

    /** Coordenadas del classpath de runtime del núcleo que no están en la lista cerrada (AT-M01). */
    fun coreClasspathViolations(coordinates: Collection<String>): List<String> =
        coordinates.distinct().sorted()
            .filter { it !in ALLOWED_CORE_TRANSITIVE_COORDINATES }
            .map { "coordenada fuera de la lista cerrada del núcleo: $it" }

    /**
     * Librería de integración → módulo dueño (PLAN M-1, AT-M02). La clave es un grupo (cubre sus subgrupos: el grupo
     * `com.fasterxml.jackson.core` cae bajo `com.fasterxml.jackson`) o un grupo con prefijo de artefacto (`g:a`).
     * Gana la clave más larga.
     */
    val THIRD_PARTY_OWNER_BY_GROUP: Map<String, String> = mapOf(
        "io.valkey" to "valkey",
        "com.fasterxml.jackson" to "jackson2",
        "tools.jackson" to "jackson3",
        "io.opentelemetry" to "opentelemetry",
        "com.github.ben-manes.caffeine" to "core",
        "at.yawk.lz4" to "compression",
        "org.jetbrains.kotlinx:kotlinx-serialization" to "kotlinx",
    )

    /** Grupos compartidos permitidos en cualquier módulo (PLAN M-1): Kotlin, annotations, slf4j y coroutines. */
    private val SHARED_GROUPS: Set<String> = setOf("org.jetbrains", "org.jetbrains.kotlin", "org.slf4j")
    private val SHARED_ARTIFACT_PREFIXES: List<String> = listOf("org.jetbrains.kotlinx:kotlinx-coroutines")

    /**
     * Excepciones medidas (ADR-007), por módulo y por artefacto exacto. jackson3 arrastra jackson-annotations, que
     * Jackson 3 sigue publicando bajo el grupo com.fasterxml.jackson.core; no se generaliza a todo el grupo.
     */
    val OWNERSHIP_EXCEPTIONS: Map<String, Set<String>> = mapOf(
        "smart-cache-jackson3" to setOf("com.fasterxml.jackson.core:jackson-annotations"),
    )

    private fun groupOf(coordinate: String): String = coordinate.substringBefore(':')

    private fun matchesGroup(group: String, key: String): Boolean = group == key || group.startsWith("$key.")

    /** Dueño de una coordenada según THIRD_PARTY_OWNER_BY_GROUP, o null si no es librería de integración. */
    internal fun ownerOf(coordinate: String, table: Map<String, String> = THIRD_PARTY_OWNER_BY_GROUP): String? {
        val group = groupOf(coordinate)
        return table.entries
            .filter { (key, _) ->
                if (key.contains(':')) coordinate.startsWith(key) else matchesGroup(group, key)
            }
            .maxByOrNull { it.key.length }
            ?.value
    }

    private fun isShared(coordinate: String): Boolean {
        val group = groupOf(coordinate)
        return group in SHARED_GROUPS || SHARED_ARTIFACT_PREFIXES.any { coordinate.startsWith(it) }
    }

    /**
     * Librerías de integración en módulos que no las poseen (AT-M02). Entrada: coordenadas group:name del
     * compileClasspath de cada módulo, por nombre de proyecto (smart-cache-core, ...).
     */
    fun ownershipViolations(byModule: Map<String, Collection<String>>): List<String> =
        byModule.entries.sortedBy { it.key }.flatMap { (module, coordinates) ->
            val moduleName = module.removePrefix("smart-cache-")
            coordinates.distinct().sorted().mapNotNull { coordinate ->
                if (isShared(coordinate) || coordinate in OWNERSHIP_EXCEPTIONS[module].orEmpty()) return@mapNotNull null
                val owner = ownerOf(coordinate) ?: return@mapNotNull null
                if (owner == moduleName) null else "$module usa $coordinate, cuyo dueño es $owner"
            }
        }

    /** Nombre del paquete base a partir del grupo: los guiones pasan a guiones bajos (PLAN §4.1). */
    fun basePackageName(group: String): String = group.replace('-', '_')

    /** Ruta de paquete de BASE_PKG a partir del grupo: puntos a barras, guiones a guiones bajos, con barra final. */
    fun basePackagePath(group: String): String = group.replace('.', '/').replace('-', '_') + "/"

    /**
     * Entradas de un JAR que no están bajo BASE_PKG ni bajo META-INF (AT-M05). Un directorio que es prefijo de
     * BASE_PKG (io/, io/github/) se permite como entrada de directorio.
     */
    fun jarEntryViolations(entries: Collection<String>, basePath: String): List<String> =
        entries.filterNot { entry ->
            entry.startsWith("META-INF/") ||
                entry.startsWith(basePath) ||
                (entry.endsWith("/") && basePath.startsWith(entry))
        }.sorted()

    /**
     * Tipos de terceros que la API pública de un módulo puede exponer (PLAN M-4, DM-16). Lista cerrada: cualquier
     * otro tipo externo falla AT-M03. jackson3 → JsonMapper queda [VERIFICAR] en el plan.
     */
    val M4_ALLOWED_EXTERNAL_TYPES_BY_MODULE: Map<String, Set<String>> = mapOf(
        "valkey" to setOf("glide.api.BaseClient"),
        "jackson2" to setOf("com.fasterxml.jackson.databind.ObjectMapper"),
        "jackson3" to setOf("tools.jackson.databind.json.JsonMapper"),
        "kotlinx" to setOf(
            "kotlinx.serialization.KSerializer",
            "kotlinx.serialization.json.Json",
            "kotlinx.serialization.protobuf.ProtoBuf",
        ),
        "opentelemetry" to setOf("io.opentelemetry.api.OpenTelemetry"),
    )

    /**
     * Tipos externos en la API pública de un módulo (AT-M03). Un tipo es propio si lo declara el propio módulo o cae
     * bajo el paquete base; kotlin.* y java.* están permitidos. Entrada: clase pública → tipos de su firma.
     */
    fun externalTypeViolations(module: String, classTypes: Map<String, Set<String>>, ownPackage: String): List<String> {
        val allowed = M4_ALLOWED_EXTERNAL_TYPES_BY_MODULE[module].orEmpty()
        val own = classTypes.keys
        return classTypes.entries.sortedBy { it.key }.flatMap { (cls, types) ->
            types.sorted()
                .filterNot { type ->
                    type in own || type.startsWith("kotlin.") || type.startsWith("java.") ||
                        type.startsWith("$ownPackage.") || type in allowed
                }
                .map { "$module: $cls expone $it" }
        }
    }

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
