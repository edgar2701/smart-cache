# ADR-010: Build tools (DM-3 and DM-42)
Status: Accepted
Date: 2026-12-11

## Context / question
DM-3 (PLAN §14, **DECIDED**) fixes which build tools are adopted. DM-42 (decided on 2026-12-10) adds the CycloneDX plugin for the SBOM. This ADR records those decisions and checks that each adopted tool exists in its official ecosystem. It does not reopen any decision of the maintainer.

The question is: which build tools are adopted and which not, and do the adopted ones exist as a Gradle plugin?

## Alternatives evaluated (≥ 2) and criteria
Criteria: existence of the tool or of the Gradle plugin at its official source, integration with the Gradle build, and automation versus maintenance cost.

| Tool | Decision | Discarded alternative and reason recorded in PLAN |
|---|---|---|
| Spotless + ktlint | **Adopted** (DM-3) | No alternative is recorded in PLAN. |
| Kotlin built-in ABI validation | **Adopted** (DM-3) | No alternative is recorded in PLAN. |
| CycloneDX plugin (SBOM) | **Adopted** (DM-42) | Manual SBOM with `gradle dependencies`: no standard format. No provenance: the published binary cannot be related to the code. |
| Dokka | **Not adopted** (DM-3) | Adopting it: more automation. Documentation is done with `javadoc`. |
| `com.vanniktech.maven.publish` | **Not adopted** (DM-3) | Adopting it: more automation. Publication uses `maven-publish` + `signing`; T-11.1 becomes L. |
| JMH | **Not adopted** (DM-3) | Adopting it: more automation. |

Alternatives of DM-3 and DM-42 that are not adopted, in the rows above: adopting Dokka, the publication plugin or JMH (DM-3), and the manual SBOM or the lack of provenance (DM-42).

## Method
Sources of the decision: PLAN §14, DM-3 **DECIDED** and DM-42 **DECIDED** (2026-12-10).

External checks, queried on 2026-12-11 (local date):
1. Spotless: README of the project at https://github.com/diffplug/spotless. It contains the Gradle plugin identifier `com.diffplug.spotless` and the ktlint support («ktlint 0.34+ support»). Besides, the plugin's page on the Gradle plugin portal answers with HTTP 200 (URL not linked, see Result).
2. ktlint as a Gradle plugin: the Gradle plugin portal has the plugin `org.jlleitschuh.gradle.ktlint` (HTTP 200, queried on 2026-12-11). The project uses Spotless with ktlint, as stated in point 1.
3. Kotlin built-in ABI validation: official documentation at https://kotlinlang.org/docs/gradle-binary-compatibility-validation.html (HTTP 200). It says: «The Kotlin Gradle plugin includes support for binary compatibility validation».
4. CycloneDX plugin for Gradle: README of the project at https://github.com/CycloneDX/cyclonedx-gradle-plugin, which contains `id 'org.cyclonedx.bom'`. The plugin's page on the Gradle plugin portal also answers (HTTP 200).

5. (2026-12-14, T-0.6 step 7) Formatting alternatives: plugin `org.jlleitschuh.gradle.ktlint` (portal, HTTP 200, latest version 15.0.1; README: minimum ktlint 1.0.1); `com.ncorti.ktfmt.gradle` (portal, latest version 0.29.0); README of Spotless (`plugin-gradle/README.md`): lists ktfmt and ktlint as Kotlin steps.
6. (2026-12-14) ABI alternatives: official documentation of the built-in validation (`abiValidation {}` with `@OptIn(ExperimentalAbiValidation::class)`, no starting version cited); README of `Kotlin/binary-compatibility-validator` (plugin `org.jetbrains.kotlinx.binary-compatibility-validator` 0.18.2, Maven Central, in maintenance mode); plugin `me.champeau.gradle.japicmp` (portal, version 0.4.6; description on the portal: Gradle plugin for JApicmp, bytecode comparison). The README of japicmp could not be read.

Environment: macOS, the system's `curl`.

## Result
- Spotless: Gradle plugin exists (`com.diffplug.spotless`), with ktlint support.
- ktlint: Gradle plugin exists on the portal (`org.jlleitschuh.gradle.ktlint`). It is used through Spotless.
- ABI validation: built into the Kotlin Gradle plugin, according to Kotlin's official documentation.
- CycloneDX: Gradle plugin exists (`org.cyclonedx.bom`).
- Versions: not fixed in this ADR. The CycloneDX discrepancy that this point noted was resolved in T-0.5 (see "Pending").
- Note: the domain of the Gradle plugin portal (`plugins.gradle.org`) has been on the AT-OS10 list for `.md` since 2026-12-11 (the maintainer's decision, note of AT-OS10). The checks of points 2 and 4 are cited by plugin name.

## Decision and consequences (affected sections of PLAN.md)
1. Spotless with ktlint, the Kotlin built-in ABI validation and the CycloneDX plugin are adopted (DM-3 and DM-42).
2. Dokka (the API documentation is generated with `javadoc`), the `com.vanniktech.maven.publish` plugin (publication uses `maven-publish` + `signing`) and JMH are not adopted (DM-3).
3. Consequences in PLAN §11: T-11.1 becomes L because of the use of `maven-publish` + `signing`; the CycloneDX SBOM and the provenance attestation go in `release.yml` (T-11.2, ADR-028). For 0.1.0 it is not applied: it is published from the maintainer's machine, without `release.yml`, attestation or SBOM (PLAN.md §7, task 9), and the API documentation goes in the sources JAR, without generated `javadoc`.
4. T-0.5 fixes the plugin versions in `gradle/libs.versions.toml`, with the CycloneDX discrepancy noted above.

## Alternatives evaluated for Spotless+ktlint and for ABI validation (2026-12-14)

Closes the debt of T-0.6 point 7 (issue #13). Criteria: existence verified at the official source, integration with the Gradle build, maintenance status and cost for the project.

**Formatting (Spotless + ktlint):**

| Option | Verification | Result |
|---|---|---|
| A. Spotless + ktlint (**adopted**, DM-3) | Plugin `com.diffplug.spotless` 8.12.0 on portal and Maven Central; README with ktlint support | Kept. A single formatting plugin, ktlint 1.8.0 fixed in the catalog |
| B. Direct ktlint plugin, `org.jlleitschuh.gradle.ktlint` | Portal (200), latest version 15.0.1; README: minimum ktlint 1.0.1 | Discarded: same formatter without Spotless, and DM-3 already fixes Spotless. Compatibility with ktlint 1.8.0 not tested |
| C. Spotless with ktfmt instead of ktlint | README of Spotless: ktfmt is a Kotlin step | Discarded: it changes the code style (ktfmt, not ktlint) and DM-3 fixes ktlint. Changing it requires a decision of the maintainer |

**ABI validation:**

| Option | Verification | Result |
|---|---|---|
| A. Built-in validation of the Kotlin Gradle plugin (**adopted**, DM-3) | Official documentation: `abiValidation {}` | Kept, with a risk: the feature is marked as experimental (`@OptIn(ExperimentalAbiValidation)`). Mitigation: Kotlin version fixed at 2.3.21, API dump in the repository (T-R.1) and review when changing Kotlin |
| B. kotlinx binary-compatibility-validator 0.18.2 | Maven Central and portal; README: the plugin is in maintenance mode and new features go to the built-in validation | Discarded as first option: it gets no new features. It is the fallback alternative if the built-in one changes incompatibly |
| C. japicmp (`me.champeau.gradle.japicmp` 0.4.6) | Portal: Gradle plugin for JApicmp, which compares bytecode | Discarded in this review: it compares bytecode, not the Kotlin API, and was not tested with Kotlin 2.3. It is not an alternative verified as working |

Compliance with the template (≥ 2 alternatives per tool): formatting has two verified alternatives (B and C). ABI has one verified alternative (B) and one evaluated only by its description (C); it is recorded as such and not taken as tested.

## Pending
- Debt of T-0.6 point 7 resolved in the "Alternatives evaluated" section of this ADR (2026-12-14).
- The CycloneDX discrepancy (3.6.1 versus 1.4.0) was resolved in T-0.5: the plugin `org.cyclonedx.bom` is used at 3.6.1 (`gradle/libs.versions.toml`, ADR-027).
