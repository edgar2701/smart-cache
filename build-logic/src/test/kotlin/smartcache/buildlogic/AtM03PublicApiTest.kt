// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import smartcache.buildlogic.fixtures.HiddenMemberApi
import smartcache.buildlogic.fixtures.LeakyApi
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.TypeVariable
import java.lang.reflect.WildcardType
import java.net.URLClassLoader

// AT-M03 publicApi_exposesNoThirdPartyTypes (docs/plan/ACCEPTANCE-TESTS.md, §7; PLAN M-4 y DM-16; ADR-007).
// La API pública de cada módulo no expone tipos de terceros, salvo la lista cerrada M4_ALLOWED_EXTERNAL_TYPES.
// Se leen las clases compiladas del módulo y su classpath de runtime; se excluyen ..internal.. y @InternalSmartCacheApi.

private val API_MODULES = listOf("core", "valkey", "jackson2", "jackson3", "kotlinx", "compression", "opentelemetry", "testkit")

/** Tipos que aparecen en la firma pública de una clase: supertipos, constructores, métodos, campos y genéricos. */
internal fun publicTypeNames(clazz: Class<*>): Set<String> {
    val names = mutableSetOf<String>()
    fun add(type: Type?) {
        when (type) {
            null -> Unit
            is Class<*> -> {
                var base: Class<*> = type
                while (base.isArray) base = base.componentType
                if (!base.isPrimitive) names += base.name
            }
            is ParameterizedType -> {
                add(type.rawType)
                type.actualTypeArguments.forEach(::add)
            }
            is WildcardType -> {
                type.upperBounds.forEach(::add)
                type.lowerBounds.forEach(::add)
            }
            is TypeVariable<*> -> type.bounds.forEach(::add)
            is java.lang.reflect.GenericArrayType -> add(type.genericComponentType)
        }
    }
    fun visible(modifiers: Int) = Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers)
    // PLAN M-4: se excluyen los miembros con @InternalSmartCacheApi, no solo las clases.
    fun exposed(element: java.lang.reflect.AnnotatedElement, modifiers: Int) =
        visible(modifiers) && element.annotations.none { it.toString().contains("InternalSmartCacheApi") }
    add(clazz.genericSuperclass)
    clazz.genericInterfaces.forEach(::add)
    clazz.declaredConstructors.filter { exposed(it, it.modifiers) }.forEach { c: Constructor<*> ->
        c.genericParameterTypes.forEach(::add)
    }
    clazz.declaredMethods.filter { exposed(it, it.modifiers) }.forEach { m: Method ->
        add(m.genericReturnType)
        m.genericParameterTypes.forEach(::add)
    }
    clazz.declaredFields.filter { exposed(it, it.modifiers) }.forEach { add(it.genericType) }
    return names
}

/** Clases de un paquete ..internal.. (se excluyen de la comprobación, PLAN M-4). */
internal fun isInternalName(className: String): Boolean = ".internal." in ".$className."

/** Tipos públicos de cada clase compilada de un módulo, por nombre de clase. */
internal fun publicClassTypes(classesDir: File, runtimeClasspath: List<File>): Map<String, Set<String>> {
    val urls = (listOf(classesDir) + runtimeClasspath).map { it.toURI().toURL() }.toTypedArray()
    val loader = URLClassLoader(urls, ClassLoader.getPlatformClassLoader())
    return classesDir.walkTopDown()
        .filter { it.isFile && it.name.endsWith(".class") }
        .map { it.relativeTo(classesDir).path.removeSuffix(".class").replace(File.separatorChar, '.') }
        .filterNot { isInternalName(it) }
        .mapNotNull { name ->
            val clazz = Class.forName(name, false, loader)
            val hidden = clazz.annotations.any { it.toString().contains("InternalSmartCacheApi") }
            if (!Modifier.isPublic(clazz.modifiers) || hidden) null else name to publicTypeNames(clazz)
        }
        .toMap()
}

@Tag("AT-M03")
class AtM03PublicApiTest {

    @TempDir
    lateinit var workDir: File

    /** Ruta del classpath de runtime de cada módulo, leída con un init script de TestKit. */
    private fun runtimeClasspaths(): Map<String, List<File>> {
        val probe = File(workDir, "runtime-classpath.gradle").apply { writeText(RUNTIME_CLASSPATH_PROBE) }
        val args = API_MODULES.map { ":smart-cache-$it:classes" } + listOf("--init-script", probe.absolutePath)
        val output = GradleRunner.create()
            .withProjectDir(repoRoot())
            .withArguments(args)
            .withTestKitDir(testKitHome())
            .build()
            .output
        val byModule = linkedMapOf<String, MutableList<File>>()
        // MULTILINE: sin él, ^ y $ solo casan con el inicio y el fin de toda la salida y no se lee ninguna línea.
        Regex("""^C[PC]\|([^|]+)\|(.+)$""", RegexOption.MULTILINE).findAll(output).forEach { match ->
            byModule.getOrPut(match.groupValues[1].removePrefix("smart-cache-")) { mutableListOf() }
                .add(File(match.groupValues[2].trim()))
        }
        return byModule
    }

    @Test
    fun publicApi_exposesNoThirdPartyTypes() {
        val classpaths = runtimeClasspaths()
        // Mismo paquete base que AT-M05 (PLAN §4.1: los guiones del grupo pasan a guiones bajos).
        val ownPackage = ModularityRules.basePackageName(basePackageGroupFromGradleProperties())
        val problems = mutableListOf<String>()
        for (module in API_MODULES) {
            val classesDir = File(repoRoot(), "smart-cache-$module/build/classes/kotlin/main")
            // Guard: sin classpath leído, las firmas con tipos de terceros no se cargarían y la prueba no probaría nada.
            assertTrue(classpaths[module].orEmpty().any { it.name.startsWith("kotlin-stdlib") }, "$module: sin classpath leído")
            val classTypes = publicClassTypes(classesDir, classpaths[module].orEmpty())
            // Guard: un módulo sin clases analizadas pasaría vacío y no probaría nada.
            assertTrue(classTypes.isNotEmpty(), "$module: no se analizó ninguna clase pública")
            problems += ModularityRules.externalTypeViolations(module, classTypes, ownPackage)
        }
        assertEquals(emptyList<String>(), problems)
    }

    // NEG: un tipo externo no listado falla; un tipo listado de otro módulo también; el listado en su módulo pasa.
    // Y un fixture real con TestInfo en su firma pública lo reporta por reflexión.
    @Test
    fun publicApi_exposesNoThirdPartyTypes_neg() {
        val own = "io.github.edgar2701.smartcache"
        val unlisted = ModularityRules.externalTypeViolations(
            "core", mapOf("$own.Api" to setOf("com.fasterxml.jackson.databind.ObjectMapper")), own,
        )
        assertTrue(unlisted.any { it.contains("ObjectMapper") }, unlisted.toString())

        val otherModule = ModularityRules.externalTypeViolations(
            "jackson3", mapOf("$own.Api" to setOf("com.fasterxml.jackson.databind.ObjectMapper")), own,
        )
        assertTrue(otherModule.any { it.contains("ObjectMapper") }, otherModule.toString())

        val listed = ModularityRules.externalTypeViolations(
            "jackson2", mapOf("$own.Api" to setOf("com.fasterxml.jackson.databind.ObjectMapper")), own,
        )
        assertEquals(emptyList<String>(), listed)

        val fixtureName = LeakyApi::class.java.name
        val fixture = ModularityRules.externalTypeViolations(
            "fixture", mapOf(fixtureName to publicTypeNames(LeakyApi::class.java)), "smartcache.buildlogic.fixtures",
        )
        assertTrue(fixture.any { it.contains("org.junit.jupiter.api.TestInfo") }, fixture.toString())
    }

    // NEG de exclusiones: un miembro con @InternalSmartCacheApi no cuenta, y el visible sí; un paquete ..internal.. se
    // excluye y un paquete que solo contiene la palabra no.
    @Test
    fun publicApi_exclusions_neg() {
        val members = publicTypeNames(HiddenMemberApi::class.java)
        assertTrue(!members.contains("org.junit.jupiter.api.TestInfo"), "el miembro interno cuenta: $members")
        assertTrue(members.contains("java.lang.String"), "el miembro visible no cuenta: $members")
        assertTrue(isInternalName("io.github.edgar2701.smartcache.internal.Engine"), "no excluye ..internal..")
        assertTrue(!isInternalName("io.github.edgar2701.smartcache.internals.Engine"), "excluye un paquete que no es internal")
    }

    // NEG de la tubería completa: publicClassTypes excluye el paquete ..internal.. y la clase anotada, no solo las
    // piezas por separado. Los fixtures compilados se copian a un directorio aparte para leerlos como un módulo.
    @Test
    fun publicClassTypes_excludesInternalPackagesAndAnnotatedClasses_neg() {
        val compiledFixtures = File(HiddenMemberApi::class.java.protectionDomain.codeSource.location.toURI())
            .resolve("smartcache/buildlogic/fixtures")
        val classesDir = File(workDir, "classes")
        compiledFixtures.copyRecursively(File(classesDir, "smartcache/buildlogic/fixtures"), overwrite = true)
        val runtime = System.getProperty("java.class.path").split(File.pathSeparator).map(::File)

        val types = publicClassTypes(classesDir, runtime)
        val base = "smartcache.buildlogic.fixtures"
        assertTrue(types.containsKey("$base.HiddenMemberApi"), "no se analizó el fixture visible: ${types.keys}")
        assertTrue(!types.containsKey("$base.HiddenClassApi"), "la clase anotada no se excluye: ${types.keys}")
        assertTrue(!types.containsKey("$base.internal.InternalLeaky"), "el paquete ..internal.. no se excluye: ${types.keys}")
        assertTrue(
            types.getValue("$base.HiddenMemberApi").none { it == "org.junit.jupiter.api.TestInfo" },
            "el miembro anotado cuenta: ${types.getValue("$base.HiddenMemberApi")}",
        )
    }

    private companion object {
        // Init script: imprime CP|<proyecto>|<ruta> por cada entrada del runtimeClasspath de los módulos.
        val RUNTIME_CLASSPATH_PROBE = """
            gradle.projectsEvaluated {
                rootProject.allprojects { p ->
                    if (!p.name.startsWith('smart-cache-')) { return }
                    def sets = p.extensions.findByName('sourceSets')
                    def main = sets?.findByName('main')
                    if (main == null) { return }
                    // CP = runtimeClasspath, CC = compileClasspath: las librerías compileOnly (M-3) solo están en CC.
                    (main.runtimeClasspath.files.collect { ['CP', it] } + main.compileClasspath.files.collect { ['CC', it] }).each { pair ->
                        def f = pair[1]
                        println pair[0] + '|' + p.name + '|' + f.absolutePath
                    }
                }
            }
        """.trimIndent()
    }
}
