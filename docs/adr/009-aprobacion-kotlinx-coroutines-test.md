# ADR-009: Aprobación de kotlinx-coroutines-test (DM-2)
Estado: Aceptado
Fecha: 2026-12-11

## Contexto / pregunta
DM-2 (PLAN §14) pregunta si se añade `org.jetbrains.kotlinx:kotlinx-coroutines-test` como dependencia de prueba. El mantenedor la aprobó el 2026-11-23. Este ADR registra esa aprobación y comprueba en Maven Central que el artefacto existe y qué versión estable devuelve la búsqueda.

La pregunta es: ¿existe `kotlinx-coroutines-test` en Maven Central y cuál es su versión estable más reciente? Este ADR no fija ninguna versión: la fija T-0.5 en `gradle/libs.versions.toml`.

## Alternativas evaluadas (≥ 2) y criterios
Criterios: publicación oficial en Maven Central, mantenimiento a cargo del mismo proyecto que `kotlinx-coroutines`, y coste de mantener código propio.

A. **Usar `org.jetbrains.kotlinx:kotlinx-coroutines-test` como dependencia de prueba (aprobada).** Artefacto del mismo grupo que `kotlinx-coroutines`, publicado en Maven Central. No hay código propio que mantener. Coste: una dependencia de prueba más.

B. **Puerto `Scheduler` propio.** Descartado (PLAN §14, DM-2, D-25). Coste: código de prueba propio que mantener, en lugar de una biblioteca oficial.

## Método
Fuente de la decisión: PLAN §14, DM-2 **DECIDIDA**, aprobada por el mantenedor el 2026-11-23.

Comprobación externa, consulta del 2026-12-11 (fecha local):
```
curl -s 'https://search.maven.org/solrsearch/select?q=g:org.jetbrains.kotlinx+AND+a:kotlinx-coroutines-test&rows=1&wt=json'
```
Página del artefacto en Maven Central: https://central.sonatype.com/artifact/org.jetbrains.kotlinx/kotlinx-coroutines-test

Entorno: macOS, `curl` del sistema. La primera llamada a la API de búsqueda no conectó (HTTP 000); a la tercera devolvió HTTP 200. Se repitió hasta obtener respuesta.

## Resultado
- La búsqueda devuelve `numFound: 1` para `g:org.jetbrains.kotlinx` y `a:kotlinx-coroutines-test`: el artefacto existe en Maven Central.
- `latestVersion` devuelto por la búsqueda: **1.10.2**.
- La página del artefacto en Maven Central (consulta del mismo día) lista **1.11.0** como la versión estable más alta, y el índice de versiones del repositorio también la incluye.
- Discrepancia: la API de búsqueda y el repositorio no dan la misma versión más reciente. No se resuelve en este ADR. T-0.5 debe comprobarla en el repositorio en el momento de fijar la versión.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
1. Se aprueba `org.jetbrains.kotlinx:kotlinx-coroutines-test` como dependencia de prueba (DM-2). No se implementa un puerto `Scheduler` propio (D-25).
2. La versión la fija T-0.5 en `gradle/libs.versions.toml`, con fecha de consulta (§11, T-0.5; dependencias de prueba de §9.1). Este ADR no fija versión. T-0.5 debe resolver la discrepancia 1.10.2 / 1.11.0 antes de fijarla.
