# ADR-007: Repository build checks
Status: Accepted. Adapted on 2026-12-21 (Task 1): the plan has a single module and this decision is reduced to what is still in force.
Date: 2026-12-15

## Context / question
This ADR was born with modularity rules for eight modules and a BOM: a closed list of core coordinates, a table of the owner of each integration library, third-party types allowed in each public API, packages of the JARs and a copy of the repo without optional modules. The current plan (PLAN.md §4, decision C) has **a single module**, `smart-cache`, which depends directly on Caffeine, kotlinx.serialization, kotlinx.coroutines and GLIDE. Those rules watched a structure that no longer exists.

The question is: which repository build checks are still justified with a single module, and where does each come from?

## Alternatives evaluated (≥ 2) and criteria
Criteria: that the check runs in the build or in CI, that it fails on a negative fixture and that its maintenance cost is low.

| Option | Decision | Reason |
|---|---|---|
| A. Keep only the checks that do not depend on the multi-module structure: SPDX header (AT-OS02), CI matrix (AT-OS08), workflow safety (AT-OS09), personal data hygiene (AT-OS10) and bytecode level (AT-M09) | **Adopted** | Each has its negative fixture and still protects the repository with one module. |
| B. Also keep the modularity rules (AT-M01…M16) adapted to one module | Discarded | The public API of the only module is watched by the ABI dump (`checkKotlinAbi`, part of `check`). The list of runtime dependencies is fixed by the version catalog and the dependency verification (ADR-027). The per-module rules have nothing left to separate. |
| C. Keep no build rule | Discarded | The license header, the workflow permissions and the personal data hygiene are not covered by any other tool. |

## Method
- The rules live in `build-logic/src/main/kotlin/smartcache/buildlogic/` (`SourceHeaderRules`, `WorkflowRules`, `HygieneRules`) and their tests in `build-logic/src/test/kotlin/smartcache/buildlogic/`, each with its negative test.
- AT-M09 reads the compiled classes of `smart-cache` and checks that all are Java 11 bytecode (class version 55). The `test` task of `build-logic` compiles the module first (`compileModuleForBytecodeTest`): there is no previous step to remember.
- The tests run with `./gradlew -p build-logic cleanTest test`, in the `ci` job of the workflow.

## Result
- Five checks remain: AT-OS02, AT-OS08, AT-OS09, AT-OS10 and AT-M09.
- AT-M01, AT-M02, AT-M03, AT-M04, AT-M05, AT-M06, AT-M07, AT-M08, AT-M10, AT-M11, AT-M12, AT-M16, AT-S01, the check of consumption from Kotlin 2.3 and the tests of module structure and tool quality are removed, along with their rules (`ModularityRules`, `PomRules`) and the plugins for JAR size and red tests.
- The list of transitive coordinates measured in the original version of this ADR (Caffeine 3.3.1, kotlinx.coroutines 1.11.0) stays in the git history; the one in force is that of `gradle/verification-metadata.xml`.

## Decision and consequences (affected sections of PLAN.md)
- **Decision:** alternative A.
- **PLAN §4, decision C and §6:** a single module; the multi-module rules are removed in task 1.
- **Pending:** if modules are ever separated (decision C allows it), the rules of dependency ownership and of public API are recovered from the git history and adapted.
