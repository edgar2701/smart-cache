// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

// Reglas de alcance y de versión mínima sobre el POM publicado (PLAN M-3, M-12, D-24; AT-M10, AT-M12). Funciones
// puras: las pruebas les pasan el XML de un POM, real o sintético.

object PomRules {

    /** Dependencia de un POM: coordenada group:artifact, alcance Maven y versión declarada. */
    data class PomDependency(val coordinate: String, val scope: String, val version: String?)

    /**
     * Alcance esperado de la API pública de cada módulo (PLAN M-3, M-12). api → compile; implementation → runtime;
     * el alcance provided se usa para compileOnly. Glide es api en valkey (M-3); su verificación PGP queda pendiente
     * (plan-defect PLAN-DEFECT-001), pero la regla de alcance se mantiene: se prueba con un POM de prueba.
     */
    val EXPECTED_SCOPES_BY_MODULE: Map<String, Map<String, String>> = mapOf(
        "valkey" to mapOf("io.valkey:valkey-glide" to "compile"),
        "kotlinx" to mapOf(
            "org.jetbrains.kotlinx:kotlinx-serialization-json" to "compile",
            "org.jetbrains.kotlinx:kotlinx-serialization-protobuf" to "compile",
        ),
        "compression" to mapOf("at.yawk.lz4:lz4-java" to "runtime"),
    )

    /**
     * Librerías de terceros que los módulos de integración declaran provided, con su versión mínima (DM-13). Son las
     * constantes MIN_VERSION_JACKSON2, MIN_VERSION_JACKSON3 y MIN_VERSION_OTEL_API de PLAN §5.6; la prueba de AT-M10
     * fija estos valores contra el plan.
     */
    val PROVIDED_MINIMUM_BY_MODULE: Map<String, Map<String, String>> = mapOf(
        "jackson2" to mapOf("com.fasterxml.jackson.core:jackson-databind" to "2.21"),
        "jackson3" to mapOf("tools.jackson.core:jackson-databind" to "3.1"),
        "opentelemetry" to mapOf("io.opentelemetry:opentelemetry-api" to "1.40"),
    )

    /**
     * Dependencias directas del POM: project/dependencies/dependency. No cuentan las de dependencyManagement ni las de
     * profiles, que no son dependencias del artefacto publicado.
     */
    fun dependencies(pomXml: String): List<PomDependency> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(ByteArrayInputStream(pomXml.toByteArray(Charsets.UTF_8)))
        return document.documentElement
            .childElements("dependencies")
            .flatMap { it.childElements("dependency") }
            .map { element ->
                PomDependency(
                    coordinate = "${text(element, "groupId")}:${text(element, "artifactId")}",
                    scope = text(element, "scope").ifEmpty { "compile" },
                    version = text(element, "version").ifEmpty { null },
                )
            }
    }

    /** Hijos directos de un elemento con ese nombre (sin bajar a los descendientes). */
    private fun Element.childElements(name: String): List<Element> =
        (0 until childNodes.length)
            .mapNotNull { childNodes.item(it) as? Element }
            .filter { it.tagName == name }

    private fun text(element: Element, tag: String): String =
        element.getElementsByTagName(tag).item(0)?.textContent?.trim().orEmpty()

    /** Problemas de alcance: falta la dependencia, o su alcance no es el esperado (AT-M10, AT-M12). */
    fun scopeViolations(pomName: String, dependencies: List<PomDependency>, expected: Map<String, String>): List<String> =
        expected.entries.sortedBy { it.key }.mapNotNull { (coordinate, scope) ->
            val dependency = dependencies.firstOrNull { it.coordinate == coordinate }
            when {
                dependency == null -> "$pomName: falta $coordinate"
                dependency.scope != scope -> "$pomName: $coordinate tiene alcance ${dependency.scope}, debe ser $scope"
                else -> null
            }
        }

    /** Problemas de versión: la declarada no llega a la mínima (AT-M10). Una dependencia ausente no se cuenta aquí. */
    fun minimumVersionViolations(pomName: String, dependencies: List<PomDependency>, minimums: Map<String, String>): List<String> =
        minimums.entries.sortedBy { it.key }.mapNotNull { (coordinate, minimum) ->
            val dependency = dependencies.firstOrNull { it.coordinate == coordinate } ?: return@mapNotNull null
            val declared = dependency.version
            if (declared == null || compareVersions(declared, minimum) < 0) {
                "$pomName: $coordinate versión $declared, por debajo de la mínima $minimum"
            } else {
                null
            }
        }

    /** Compara versiones numéricas por componentes (2.21.9 frente a 2.21): menos de 0, igual 0, más de 0. */
    fun compareVersions(a: String, b: String): Int {
        val left = a.split('.').map { it.toIntOrNull() ?: 0 }
        val right = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (index in 0 until maxOf(left.size, right.size)) {
            val diff = left.getOrElse(index) { 0 }.compareTo(right.getOrElse(index) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }
}
