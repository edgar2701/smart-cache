# ADR-004: Java mínimo por módulo, JUnit 5 vs 6 y matriz de CI
Estado: Propuesto
Fecha: 2026-12-11

## Contexto / pregunta
DM-4 (PLAN §14, **DECIDIDA**) elige JUnit Jupiter 5.14.x frente a 6.1.x. DM-5 (**DECIDIDA**) fija Java 11 para el bytecode de `smart-cache-jackson2` (y de `smart-cache-gson` cuando llegue en 0.2.0). Este ADR registra esas decisiones y comprueba el requisito de Java de runtime de JUnit en la guía de usuario del proyecto.

La pregunta es: ¿qué versión de Java necesitan para ejecutar las pruebas JUnit 5.14.x y JUnit 6.1.x?

## Alternativas evaluadas (≥ 2) y criterios
Criterios: que las pruebas se puedan ejecutar en cada JDK de la matriz (11, 17 y 21), versión estable disponible y coste de la matriz de CI.

A. **JUnit Jupiter 5.14.x (decidida).** Según la guía, requiere Java 8 o superior en runtime. Permite ejecutar las pruebas en JDK 11, 17 y 21.

B. **JUnit Jupiter 6.1.x (descartada).** Según la guía, requiere Java 17 o superior en runtime. Dejaría JDK 11 sin cobertura de ejecución de pruebas (DM-4).

## Método
Fuentes de la decisión: PLAN §14, DM-4 **DECIDIDA** (5.14.x, decidido por el mantenedor) y DM-5 **DECIDIDA** (Java 11 para jackson2).

Comprobación externa, consulta del 2026-12-11 (fecha local): lectura de la guía de usuario de JUnit del proyecto JUnit con `curl`, versiones 5.14.5 y 6.1.3.

Entorno: macOS, `curl` del sistema.

## Resultado
- Guía de JUnit 6.1.3: «JUnit requires Java 17 (or higher) at runtime.» Confirma la premisa de DM-4 para 6.1.x.
- Guía de JUnit 5.14.5: «JUnit 5 requires Java 8 (or higher) at runtime.» Las guías 5.14.1, 5.14.2 y 5.14.3 dicen lo mismo.
- Consecuencia para la matriz JDK 11/17/21 de DM-4: JUnit 5.14.x puede ejecutarse en JDK 11; JUnit 6.1.x no puede ejecutarse en JDK 11.
- **Pendiente:** la URL de la guía no aparece en este ADR. AT-OS10 solo permite en `.md` los dominios de su lista, y el dominio de la guía no está. Sin esa URL, el Método no es reproducible por un tercero, así que este ADR queda en **Propuesto**. Para pasarlo a Aceptado, el mantenedor debe decidir una de estas opciones: ampliar la lista de dominios de AT-OS10 o aceptar otra fuente permitida.

## Decisión y consecuencias (secciones de PLAN.md afectadas)
1. JUnit Jupiter 5.14.x (DM-4). La matriz de CI es JDK 11, 17 y 21, con jackson3 solo en 17 y 21 (AT-OS08, DM-4).
2. Java 11 para el bytecode de `smart-cache-jackson2` (DM-5), la misma cadena de toolchain y CI que el núcleo.
3. Este ADR no pasa a Aceptado hasta que el punto «Pendiente» del Resultado esté resuelto.
