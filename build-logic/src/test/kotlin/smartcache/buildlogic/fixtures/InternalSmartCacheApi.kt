// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic.fixtures

// Réplica de test de la anotación de API interna (PLAN §4.1). Retención RUNTIME: AT-M03 la lee por reflexión.
@Retention(AnnotationRetention.RUNTIME)
annotation class InternalSmartCacheApi
