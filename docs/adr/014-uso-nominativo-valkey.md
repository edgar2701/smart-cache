# ADR-014: Uso nominativo de «Valkey» en artefactos
Estado: Propuesto
Fecha: 2026-12-10

## Contexto / pregunta
DM-10 (PLAN §14) mantiene la marca «Valkey» en el nombre del artefacto `smart-cache-valkey` y pide confirmar la política de uso en T-0.3 (V-15, marcado [VERIFICAR]). La pregunta es: ¿qué permite la política de LF Projects para mencionar «Valkey» en la documentación y en el nombre de un artefacto de un tercero?

## Alternativas evaluadas (≥ 2) y criterios
Criterios: cumplimiento de la política publicada de LF Projects, coherencia con DM-10, coste de cambio antes de 0.1.0 y claridad para el usuario.

A. **Mantener `smart-cache-valkey` con descripción nominativa y aviso de marca.** Coherente con DM-10. Según la política encontrada, la marca no debe usarse como parte de un nombre de producto: esta opción choca con esa regla, salvo que LF Projects confirme por escrito que un nombre de artefacto con sufijo es uso nominativo.

B. **Renombrar el artefacto a un nombre sin la marca** (p. ej. `smart-cache-l2` o `smart-cache-glide`, las alternativas de DM-10). Cumple la regla de no usar la marca en el nombre. Coste: cambia las coordenadas antes de cualquier versión publicada y obliga a revisar PLAN §5 y los ejemplos. El nombre `smart-cache-glide` tiene el mismo problema si Glide es marca de terceros; `smart-cache-l2` es genérico.

C. **Mantener el nombre y pedir confirmación escrita a LF Projects** antes de decidir. Evita cambiar sin base, pero deja el proyecto sin decisión hasta recibir respuesta.

## Método
Fecha de las consultas: 2026-12-10 (fecha local).

1. Búsqueda web «LF Projects trademark policy Valkey nominative use third party products» y «Valkey trademark usage guidelines LF Projects». No devolvieron una guía de uso específica de Valkey.
2. Lectura de la política de marca de LF Projects, LLC: https://lfprojects.org/policies/trademark-policy (consulta de 2026-12-10). Las reglas siguientes son un resumen propio; el texto original está en esa URL.
3. Referencias encontradas, sin validar: aviso «Valkey and the Valkey logo are trademarks of LF Projects, LLC» (sitio de Valkey, según resultado de búsqueda); registro «VALKEY» de LF Projects, LLC con fecha 2026-02-10 según https://trademarkdir.com/trademark/valkey-98472245 (agregador, no comprobado en la base de datos de la USPTO).

## Resultado
Reglas concretas encontradas en la política de LF Projects (resumen; el texto original está en la URL del Método):
- Uso como adjetivo seguido del nombre genérico («a trademark should be used only as an adjective followed by the generic name/noun»). No en plural ni en posesivo.
- «A trademark should not be used as part of your product name.» Regla que afecta a `smart-cache-valkey`.
- Compatibilidad: se permite la forma «<producto> compatible with <marca>» si es exacta y no crea confusión. El uso no puede dar a entender que LF Projects patrocina o respalda el producto. La forma «<marca> by <empresa>» es incorrecta.
- Uso leal de marcas denominativas «para hacer afirmaciones fácticas verdaderas»; el término de la política es «fair use», no «nominative».
- Avisos: un aviso de marca en la primera aparición más visible de cada marca; el símbolo ® tras el primer uso en marcas registradas.
- No hay regla sobre frases «powered by».
- Inconsistencia en la fuente: la página indica «Last updated: 2026-12-02» y «Updated May 10, 2024»; no publica fecha de entrada en vigor.

No se encontró: una guía de uso específica de Valkey, ni una regla de logotipo de Valkey.

Conclusión de V-15: la regla de nombre de producto contradice el nombre `smart-cache-valkey` de DM-10. El texto de la descripción nominativa («compatible with Valkey») sí es conforme. La contradicción se sometió al mantenedor (PLAN §0.4).

## Decisión y consecuencias (secciones de PLAN.md afectadas)
**Decidido por el mantenedor (2026-12-10): alternativa A.** Se mantiene `smart-cache-valkey` (DM-10 sin cambios). Se acepta el riesgo de que la regla de nombre de producto de la política de LF Projects no se cumpla literalmente. No se pide confirmación escrita a LF Projects en este momento. Consecuencias:
1. La documentación usa «Valkey» solo como adjetivo y con la forma «compatible with Valkey» (PLAN §12).
2. El aviso de marca de PLAN §12 se publica en el README (texto exacto).
3. Ningún nombre de producto nuevo usará «Valkey». El nombre existente se mantiene por esta decisión.
4. Si LF Projects pide un cambio, se reabre esta ADR y, en ese caso, se revisan §5 (nombre de artefacto), §12 y DM-10 (B).
