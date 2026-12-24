# ADR-000: Nombre del proyecto y colisiones conocidas
Estado: Aceptado
Fecha: 2026-12-10

## Contexto / pregunta
El proyecto se llama `smart-cache`. Hay otros proyectos con el mismo nombre o uno muy parecido, y R-14 (PLAN §10) pide decidir cómo evitar la confusión y la colisión técnica de coordenadas. La pregunta es: ¿el nombre se mantiene, y con qué coordenadas de publicación?

## Alternativas evaluadas (≥ 2) y criterios
Criterios: colisión técnica (coordenadas de Maven Central y ámbito de GitHub), confusión para el usuario, coste de cambio antes de la primera versión y cumplimiento de DM-10 y R-14.

A. **Mantener `smart-cache` con coordenadas `io.github.<github-user>`.** Sin colisión de coordenadas. Riesgo de confusión por nombre, que se mitiga con el aviso del README (T-10.1). Coste de cambio nulo: aún no hay versión publicada.

B. **Cambiar el nombre antes de 0.1.0** (por ejemplo, un prefijo o un nombre nuevo). Reduce la confusión con los proyectos existentes. Coste: rehacer identificadores, documentación y la decisión ya tomada en DM-10 y R-14.

C. **Publicar con `org.smart4j:smart-cache`.** Descartada: es un artefacto ajeno de 2014 y no es del proyecto.

## Método
Consultas de solo lectura realizadas el 2026-12-10 (fecha local). Los datos de partida son los de PLAN §3, V-16, medidos el 2026-11-23; esta ADR los repite para registrar la fecha de la comprobación:

```
curl -s "https://search.maven.org/solrsearch/select?q=a:smart-cache&rows=5&wt=json"
gh search repos "smart-cache in:name" --limit 10 --json fullName,description
```

Entorno: macOS, `curl` del sistema y `gh` CLI autenticado en modo lectura. La búsqueda de GitHub devuelve los 10 primeros resultados por nombre; no es un censo completo. No se consultó el índice de paquetes de otros ecosistemas.

## Resultado
- Maven Central: existe `org.smart4j:smart-cache` (grupo `org.smart4j`, última versión 2.2, primera publicación en 2014). Ninguna coordenada `io.github.*` aparece con ese artefacto.
- GitHub: aparecen `redis-field-engineering/redis-smart-cache` (caché SQL transparente para Redis) y `fikisipi/SmartCache` (biblioteca para respuestas Retrofit), además de otros repositorios genéricos con el mismo nombre.
- Coordenadas `io.github.<github-user>`: no hay colisión técnica con los artefactos anteriores.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
1. Se mantiene el nombre `smart-cache`, según DM-10 y R-14 (decisión del mantenedor).
2. La publicación usa coordenadas `io.github.<github-user>` (PLAN §3, V-14). No se publica bajo `org.smart4j`.
3. El README aclara que no está afiliado a los proyectos con nombre parecido (R-14, T-10.1).
4. Si aparece un proyecto que use las mismas coordenadas, se abre un ADR nuevo.
5. Secciones de PLAN afectadas: §3 (V-16), §10 (R-14), §14 (DM-10).
