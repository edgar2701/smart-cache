# smart-cache — Matriz de trazabilidad

Cadena: **REQ** (PLAN.md §10) → **pruebas** (definidas en [ACCEPTANCE-TESTS.md](ACCEPTANCE-TESTS.md), que es la **fuente única**) → **invariantes** (INV) → **tarea dueña** (PLAN.md §11).
Este archivo es **derivado**: se genera a partir de las columnas *Dueña* y *REQ* de ACCEPTANCE-TESTS.md y de la columna `Pruebas` de PLAN §11. Si difiere de ellas, el documento correcto es ACCEPTANCE-TESTS.md. `scripts/check-traceability.sh` (T-0.7) regenera las tablas y falla si:
1. un REQ de PLAN §10 no tiene ninguna prueba, o una prueba cita un REQ que no existe;
2. una prueba tiene dos dueñas o ninguna, o su dueña en ACCEPTANCE no coincide con la columna `Pruebas` de PLAN §11, o PLAN §11 lista una prueba que no existe;
3. una tarea de `Depende` no existe o hay un ciclo de dependencias;
4. una prueba de core o testkit que no es de nivel B ni CR no aparece exactamente una vez en T-R.2a/b/c1/c2/d, o aparece una que no lo es;
5. un invariante de PLAN §6.2 no tiene su prueba INV;
6. (cuando exista código) un ID no tiene exactamente un `@Tag("<ID>")` en el módulo y *source set* declarados, o un `@Tag` del código no tiene fila en ACCEPTANCE;
7. se usa un rango en lugar de una lista (gramática de IDs: `AT-K03`, `AT-S02b`, `INV-I1b`, `CT-L2-IM`, `UT-TRACKER`; en listas se hereda el prefijo, `AT-K03, K04`; no hay rangos).
8. un `TODO("<T-x.y>")` de stub no nombra la tarea de «Implementa» del Anexo A, o esa tarea no está en el cierre de `Depende` de la dueña (PLAN §9.3).

## 1. REQ → pruebas → invariantes

| REQ | Pruebas (todas con la REQ en ACCEPTANCE) | Invariantes |
|---|---|---|
| REQ-001 Uso desde Kotlin. | AT-K01, AT-K13, AT-K16 | — |
| REQ-002 Uso desde Java 11+. | AT-J01, AT-J02, AT-J02b, AT-J03, AT-J04, AT-J05, AT-J06, AT-J07, AT-J08 | — |
| REQ-003 JSON ↔ DTO con genéricos. | AT-J02, AT-J02b, AT-K02, AT-K02b, AT-K11 | — |
| REQ-004 Contrato del *loader*. | AT-J03, AT-J04, AT-J07, AT-K03, AT-K04, AT-K05, AT-K06, AT-K07, AT-K15 | INV-I6 |
| REQ-005 Fuentes de la verdad diversas y transparentes. | AT-K08, AT-K09, AT-M01, AT-OS04 | — |
| REQ-006 Configuración sencilla. | AT-C01, AT-CFG01, AT-CFG02, AT-CFG04, AT-J08, AT-K13, AT-K21 | — |
| REQ-007 Coherencia de L1 entre instancias. | AD-06, AT-K09, AT-K10, AT-K14, AT-K19, CT-BUS-IM, CT-BUS-VK, IT-01, IT-02 | INV-I1, INV-I1b, INV-I2 |
| REQ-008 Degradación segura. | AT-D05, AT-D06, AT-D07, AT-D08, AT-D09, AT-D10, AT-D11, AT-D15, AT-D16, IT-03, IT-04, IT-06 | INV-I3, INV-I4, INV-I4b, INV-I5 |
| REQ-009 Semántica de fallo de L2. | AD-02, AD-03, AD-04, AT-C04, AT-D01, AT-D02, AT-D03, AT-D04, AT-D12, AT-D13, AT-D14, AT-D20, AT-D21, AT-K18, CT-L2-IM, CT-L2-VK, IT-05 | INV-I8 |
| REQ-010 Modularidad y presupuesto de dependencias. | AD-01, AT-M01, AT-M02, AT-M03, AT-M05, AT-M06, AT-M07, AT-M08, AT-M08b, AT-M10, AT-M11, AT-M12, AT-M13, AT-M16 | — |
| REQ-011 Agnóstica de framework. | AT-M04 | — |
| REQ-012 Observabilidad en el núcleo. | AT-O01, AT-O02 | — |
| REQ-013 Catálogo único y módulo OpenTelemetry. | AD-10, AT-O03, AT-O05a, AT-O07, AT-O08a | — |
| REQ-014 Privacidad de la telemetría y de los errores. | AT-O06a, AT-S07, AT-S10a, AT-S10b, AT-S10c | — |
| REQ-015 Seguridad de serialización. | AD-08, AD-08b, AT-K17, AT-S01, AT-S02, AT-S02b, AT-S03, AT-S04, UT-FUZZ-ENVELOPE | — |
| REQ-016 Esquema del DTO en la clave y despliegue gradual. | AT-S05, AT-S06, AT-S08, IT-07, IT-09 | INV-I9 |
| REQ-017 *Heartbeat* periódico por instancia. | AD-05, AT-D09 | — |
| REQ-018 L1 acotado por entradas y por peso. | AT-K12, AT-K20, AT-N06 | — |
| REQ-019 Normas open source. | AT-DOC01, AT-OS01, AT-OS02, AT-OS04, AT-OS05, AT-OS06, AT-OS07, AT-OS10, AT-OS17 | — |
| REQ-020 Protección del repositorio activa antes de la Fase 1. | AT-OS03, AT-OS05, AT-OS09, AT-OS11 | — |
| REQ-021 Cobertura. | AT-COV01, AT-M14 | — |
| REQ-022 Compatibilidad de bytecode y JDK. | AT-M09, AT-M15, AT-OS08 | — |
| REQ-023 Uso nominativo de Valkey. | AT-OS04 | — |
| REQ-024 Invariantes. | IT-08, IT-12, UT-FLAKY | INV-I1, INV-I10, INV-I1b, INV-I2, INV-I3, INV-I4, INV-I4b, INV-I5, INV-I6, INV-I7, INV-I8, INV-I9 |
| REQ-025 Ciclo de vida. | AD-07, AT-C02, AT-C03 | INV-I7 |
| REQ-026 Formatos JSON y Protobuf (kotlinx.serialization). | AT-E01, AT-M11, AT-P01, AT-P02, AT-P03, AT-P04, AT-P05, AT-P06 | — |
| REQ-027 Compresión LZ4 por caché con umbral. | AD-14, AT-E02, AT-Z01, AT-Z02, AT-Z03, AT-Z04, AT-Z05, AT-Z06, AT-Z07, AT-Z08, AT-Z09 | — |
| REQ-028 Perfiles preconfigurados. | AT-PR01, AT-PR02, AT-PR03, AT-PR04, AT-PR05, AT-PR06, UT-PROFILE | — |
| REQ-029 Caché de ausencias (*cache penetration*). | AT-N01, AT-N02, AT-N03, AT-N04, AT-N05, AT-N06 | — |
| REQ-030 Modo de invalidación `TTL_ONLY`. | AT-T01, AT-T02, AT-T03 | — |
| REQ-031 Métricas de codec y compresión. | AT-O09 | — |
| REQ-032 Tipos soportados por formato. | AT-TY01, AT-TY02, AT-TY03, AT-TY04, AT-TY05, AT-TY06, AT-TY07, AT-TY08, AT-TY09 | — |
| REQ-033 Mensajes de error directos. | AT-MSG01 | — |
| REQ-034 Lectura de L2 no confiable, canal con ACL y operaciones seguras en cluster. | AD-17, AD-18, AT-E03, AT-E04, AT-E05, AT-S09, AT-V01, UT-FUZZ-JSONDEPTH | — |
| REQ-035 Conexión a Valkey segura por defecto. | AD-19, AD-19d, AT-CFG03, CT-ACL-VKR, CT-TLS-VKR | — |
| REQ-036 Cortacircuitos de L2. | AT-B01, AT-B02, IT-11, UT-BREAKER | — |
| REQ-037 Aislamiento por namespace. | AT-C01, IT-10 | — |
| REQ-038 Robustez del canal frente a mensajes manipulados. | AD-05b, AT-D11, AT-D17, AT-D18, AT-D19, AT-D19b, AT-D22, UT-FUZZ-WIRE | INV-I10 |
| REQ-039 Cadena de suministro y publicación verificable. | AT-OS11, AT-OS12, AT-OS13, AT-OS16, AT-OS17 | — |
| REQ-040 Contrato real automatizado y plataformas. | AT-OS14, AT-OS15, CT-BUS-VKR, CT-L2-VKR | — |

Pruebas sin REQ propio (apoyo, siempre dentro de una tarea): las `UT-*` con REQ `—` en ACCEPTANCE §13. Cada prueba citada en un criterio de PLAN §10 lleva ese REQ en ACCEPTANCE (comprobado por el script).

## 2. Invariante → prueba → tarea dueña

| Prueba | Tarea dueña |
|---|---|
| INV-I1 | T-5.2b |
| INV-I10 | T-4.6a |
| INV-I1b | T-5.2b |
| INV-I2 | T-5.3 |
| INV-I3 | T-4.6a |
| INV-I4 | T-4.6b |
| INV-I4b | T-5.2b |
| INV-I5 | T-4.4 |
| INV-I6 | T-5.2b |
| INV-I7 | T-5.1 |
| INV-I8 | T-5.2a |
| INV-I9 | T-5.4 |

INV-I1 se apoya además en UT-TRACKER (T-4.2) e INV-I6 en UT-SINGLEFLIGHT (T-2.3).

## 3. Tarea → pruebas poseídas (vista inversa; coincide con la columna `Pruebas` de PLAN §11)

| Tarea | Pruebas |
|---|---|
| T-0.2 | AT-OS03, AT-OS05 |
| T-0.3 | AT-OS01, AT-OS06, AT-OS07, AT-OS12 |
| T-0.5 | AT-OS13 |
| T-0.6 | AT-M06, AT-M09, AT-M13, AT-M14, AT-M15, AT-OS16, AT-OS17 |
| T-0.7 | UT-RED-TAG, UT-FLAKY |
| T-0.8a | AT-M01, AT-M02, AT-M03, AT-M04, AT-M05, AT-M07, AT-M11, AT-M16 |
| T-0.8b | AT-M08, AT-M10, AT-M12, AT-OS02, AT-S01 |
| T-0.9 | AT-OS08, AT-OS09, AT-OS10 |
| T-2.1 | AT-MSG01 |
| T-2.2 | UT-LOCALCACHE |
| T-2.3 | UT-SINGLEFLIGHT |
| T-2.4 | UT-CODECS, AT-K11 |
| T-2.5 | — |
| T-2.6 | AT-PR01, AT-PR03, AT-PR04, AT-PR05, AT-PR06, UT-PROFILE, AT-N05 |
| T-2.7 | AT-Z01, UT-COMPRESSOR-SPI |
| T-3.2 | CT-L2-IM, CT-BUS-IM |
| T-3.3 | UT-FAULTY |
| T-4.1 | AT-D11, UT-FUZZ-WIRE |
| T-4.2 | UT-TRACKER |
| T-4.3 | UT-ENVELOPE, AT-S04, UT-FUZZ-ENVELOPE |
| T-4.4 | UT-PUBLISHER, AT-D10, INV-I5 |
| T-4.5 | AT-D09 |
| T-4.6a | AT-D05, AT-D15, AT-D16, AT-D17, AT-D18, AT-D19, AT-D19b, AT-D22, INV-I3, INV-I10, UT-COORDINATOR |
| T-4.6b | AT-D06, AT-D07, AT-D08, INV-I4 |
| T-5.1 | AT-C02, AT-C03, AT-CFG01, AT-CFG02, AT-CFG03, INV-I7, AT-PR02, UT-JAVA-FACADE, AT-J05, AT-J06, AT-J07 |
| T-5.2a | AT-K15, AT-K17, AT-K18, AT-D01, AT-D12, INV-I8 |
| T-5.2b | AT-K01, AT-K03, AT-K04, AT-K05, AT-K06, AT-K07, AT-K08, AT-K12, AT-K13, AT-K14, AT-K19, AT-K20, INV-I1, INV-I1b, INV-I4b, INV-I6 |
| T-5.3 | AT-D02, AT-D03, AT-D04, AT-D13, AT-D14, AT-D20, AT-D21, AT-K09, AT-K10, AT-K16, AT-S03, AT-C04, AT-TY04, INV-I2 |
| T-5.4 | AT-S05, AT-S06, AT-S08, INV-I9 |
| T-5.5 | AT-J01, AT-J03, AT-J04, AT-J08 |
| T-5.7a | AT-O09, AT-Z02, AT-Z03, AT-Z04, AT-Z05, AT-Z08, AT-Z09, AT-E01, AT-E02, AT-E03, AT-E04, AT-E05, UT-ENVELOPE-EXT, UT-FUZZ-JSONDEPTH |
| T-5.7b | AT-N01, AT-N02, AT-N03, AT-N04, AT-N06 |
| T-5.8 | AT-T01, AT-T02, AT-T03 |
| T-5.9 | UT-BREAKER, AT-B01, AT-B02, AT-C01 |
| T-6.1 | AD-01 |
| T-6.2 | AD-02, AD-03, AD-04, AD-17, CT-L2-VK |
| T-6.3a | AD-05, AD-05b, AT-V01 |
| T-6.3b | AD-06, AD-18, CT-BUS-VK |
| T-6.4 | AD-07, AD-19, AD-19d |
| T-6.6 | CT-L2-VKR, CT-BUS-VKR, CT-ACL-VKR, CT-TLS-VKR, AT-OS14 |
| T-7.1 | IT-01, IT-02, IT-10 |
| T-7.2 | IT-03, IT-04, IT-05, IT-06, IT-11 |
| T-7.3 | IT-07, IT-09 |
| T-7.4 | IT-08, IT-12 |
| T-8.1 | AD-08, AT-K02, AT-J02, AT-S02, AT-S10a |
| T-8.2 | AD-08b, AT-K02b, AT-J02b, AT-S02b, AT-S10b |
| T-8.4 | AT-P01, AT-P02, AT-P03, AT-P04, AT-P05, AT-P06, AT-TY01, AT-TY02, AT-TY03, AT-TY05, AT-TY06, AT-TY08, AT-TY09, AT-S10c |
| T-8.5 | AD-14, AT-Z06, AT-OS15 |
| T-9.1 | AT-O01, AT-O02, AT-S07 |
| T-9.2 | AT-O03, AT-O05a, AT-O06a, AT-O07, AT-O08a, AD-10 |
| T-9.5 | AT-M08b, AT-COV01, AT-Z07 |
| T-10.1 | AT-OS04, AT-TY07 |
| T-10.2 | AT-S09 |
| T-10.3 | AT-DOC01 |
| T-10.4 | AT-CFG04, AT-K21 |
| T-11.2 | AT-OS11 |

Tareas sin pruebas propias (su criterio de aceptación está en PLAN §11 y en la DoD de §0.10): S-0, S-1, S-2, S-3, S-4, S-5, S-6, T-0.1, T-0.4, T-11.1, T-11.3, T-11.4, T-3.1, T-5.6, T-6.5, T-R.1, T-R.2a, T-R.2b, T-R.2c1, T-R.2c2, T-R.2d. T-R.2a, T-R.2b, T-R.2c1, T-R.2c2 y T-R.2d **escriben** en rojo pruebas que poseen otras tareas (cada una las pone en verde).

## 4. Estado de la comprobación
Generada el 2026-12-10 con un script provisional (0 errores; 222 pruebas, 77 tareas). `scripts/check-traceability.sh` (T-0.7) lo sustituye. El 2026-12-15 aplica las reglas 1 a 7 sobre PLAN.md, ACCEPTANCE-TESTS.md, TRACEABILITY.md y el código: 0 errores (221 pruebas, 77 tareas, 40 REQ). La regla 8 (stubs) empieza con T-R.1. El conteo de pruebas no está conciliado con el del script provisional (222 frente a 221).
