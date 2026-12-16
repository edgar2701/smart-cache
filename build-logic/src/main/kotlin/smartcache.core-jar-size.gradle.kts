// SPDX-License-Identifier: Apache-2.0
// verifyCoreJarSize (PLAN §6, T-0.8b; AT-M08). Se aplica solo al núcleo. Mide el JAR principal y falla si supera el
// límite. El límite de prueba es el del mecanismo (ModularityRules.CORE_JAR_MAX_BYTES_MECHANISM_TEST); el real llega
// en T-9.5. La propiedad coreJarToCheck permite medir otro archivo, para la prueba negativa.

import org.gradle.api.GradleException
import org.gradle.jvm.tasks.Jar
import smartcache.buildlogic.ModularityRules

val coreJarToCheck = providers.gradleProperty("coreJarToCheck")
    .map { file(it) }
    .orElse(tasks.named<Jar>("jar").flatMap { it.archiveFile }.map { it.asFile })

tasks.register("verifyCoreJarSize") {
    group = "verification"
    description = "Falla si el JAR del núcleo supera el límite (PLAN §6; límite de prueba en T-0.8b)."
    dependsOn(tasks.named("jar"))
    doLast {
        val jar = coreJarToCheck.get()
        // Sin archivo, length() valdría 0 y la tarea pasaría en verde: eso no es una medida.
        if (!jar.isFile) {
            throw GradleException("verifyCoreJarSize: no existe el archivo a medir: ${jar.path}")
        }
        val problem = ModularityRules.jarSizeViolation(jar.name, jar.length(), ModularityRules.CORE_JAR_MAX_BYTES_MECHANISM_TEST)
        if (problem != null) {
            throw GradleException("verifyCoreJarSize: $problem")
        }
        logger.lifecycle("verifyCoreJarSize: ${jar.name} ${jar.length()} bytes, dentro del límite de prueba")
    }
}
