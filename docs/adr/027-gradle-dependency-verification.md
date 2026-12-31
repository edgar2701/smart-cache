# ADR-027: Gradle dependency verification (SHA-256 only)
Status: Accepted. Adapted on 2026-12-21 (Task 1) to decision D of PLAN.md §4: SHA-256 checksums without PGP signatures.
Date: 2026-12-11

## Context / question
The build verifies each dependency and each plugin with Gradle (`gradle/verification-metadata.xml`), and the wrapper pins `distributionSha256Sum`. The first version of this ADR (2026-12-11) chose PGP signatures with a local keyring, one `<trusted-key>` per component and SHA-256 only for what was unsigned, with scripts to expand the trust and a list of unsigned artifacts. That machinery required cross-checking the identity of each signer, and several identities (kotlinx, lz4-java, GLIDE, Spotless and ktlint) were left without an official source.

The question is: are PGP signatures kept in the first version, or are SHA-256 checksums enough until the publication is prepared?

## Alternatives evaluated (≥ 2) and criteria
Criteria: that an altered artifact fails, that the build is reproducible, that there are no ignored keys or trust for a whole group, and that one person can do the maintenance.

A. **SHA-256 only, without signatures, keys or keyring (chosen, decision D, 2026-12-21).** `verify-metadata` at `true`, `verify-signatures` at `false`, and one SHA-256 checksum per artifact. An artifact altered after being recorded fails. What it does not cover: a malicious artifact already published at the time the checksums are generated; for that, the new checksums are cross-checked with those Maven Central publishes (see Method).

B. **PGP with a local keyring and a `<trusted-key>` per component (that of the first version).** Discarded until the publication is prepared: the keyring, the expansion script and the list of unsigned artifacts are process without a verifiable benefit while the identity of several signers has no official source. The cross-check of the keys of the runtime dependencies, done before publishing, is in ADR-032.

C. **Let Gradle download the keys during generation.** Discarded: it adds `<ignored-keys>` when a key cannot be obtained, and AT-OS13 forbids that entry.

## Method
Environment: macOS, JDK 21 for Gradle and the toolchain, Gradle 9.9.4 of the wrapper (`distributionSha256Sum` = the official `.sha256` of the distribution), Kotlin Gradle plugin 2.3.21.

Generation (Task 1), at the root and in `build-logic`, from a `verification-metadata.xml` with only the configuration (`verify-metadata` `true`, `verify-signatures` `false`):

```
./gradlew --write-verification-metadata sha256 clean build koverXmlReport
./gradlew -p build-logic --write-verification-metadata sha256 clean build
```

`koverXmlReport` is included so that the Kover agent and report generator are recorded. No entry is edited by hand.

Cross-check with Maven Central (2026-12-21), for all the entries of both files: each checksum was compared with the `.sha256` that Maven Central publishes next to the artifact. Where Central publishes no `.sha256` (older files, or artifacts such as `valkey-glide-2.6.0.jar`, `protobuf-java-4.36.2.jar` and `jspecify-1.0.1.jar`), the artifact was downloaded from Central and its SHA-256 computed. The artifacts with a module redirection name (`clikt-jvm.jar` and the like) were compared against the file their `.module` points to. The six artifacts that only the Gradle Plugin Portal serves (the plugin markers of `org.jetbrains.kotlin.jvm`, `org.jetbrains.kotlin.plugin.serialization` and `org.jetbrains.kotlinx.kover`, and `org.gradle.kotlin.*`) are not on Central with the same content: it was checked that the checksum of the file matches the body the portal serves and that the `.sha1` of the portal matches that same body.

Strict verification: `./gradlew clean build koverXmlReport` and `./gradlew -p build-logic clean build` in an empty `GRADLE_USER_HOME`, which forces downloading and verifying everything.

## Result
- Root: SHA-256 checksums of all the components of the build, without `<trusted-keys>`, `<ignored-keys>`, `<trusting>`, `<pgp>` or `regex`. `build-logic`, the same with its own.
- Cross-check with Maven Central: no differences. The only checksums that do not match the content of Central are those of the plugin markers the portal serves, and they match the portal.
- An artifact without an entry, or with an altered checksum, makes the build fail (behavior measured on 2026-12-11 with a local repository and `verify-signatures=true`; with `false` it is the same for the checksums).
- `scripts/check-gradle-verification.sh` checks the above and that there is no keyring; its test `scripts/test/test-check-gradle-verification.sh` has one negative case per rule. It covers the root, `build-logic` and `release/consumer-check`; only the last one may trust an artifact, the library itself, whose signature `release/verify-signatures.sh` checks.

## Decision and consequences (affected sections of PLAN.md)
- **Decision:** alternative A (PLAN.md §4, decision D). `gradle/verification-keyring.keys`, `build-logic/gradle/verification-keyring.keys`, `scripts/expand-gradle-trust.sh` and `docs/unsigned-dependencies.md` are removed.
- A version change regenerates the metadata with the procedure of Method and repeats the cross-check with Central.
- Version 0.1.0 is published with SHA-256 checksums only (PLAN.md §4, decision D). The identity of the signers of the runtime dependencies (kotlinx, GLIDE and the others) was cross-checked before publishing; that of GLIDE has no official source and the maintainer accepts it for 0.1.0 (ADR-032).
- The first version of this ADR, with its table of fingerprints and its deviations, is in the git history (`git show 71f5797:docs/adr/027-verificacion-dependencias-gradle.md`).
- Since Task 10.6, `release/consumer-check` has its own `gradle/verification-metadata.xml` with the same rules and one exception, a trusted artifact for the library itself, whose signature `release/verify-signatures.sh` checks. Its header in `run.sh` says how to regenerate it.
- Since Task 12.9, `scripts/check-gradle-verification.sh` also rejects, in the metadata files, comments, declarations, processing instructions (except the XML declaration at the start), `<also-trust>` and repeated settings. It also rejects the verification turned off or made lenient outside them. It scans `*.sh`, `gradlew`, `gradlew.bat`, `*.gradle`, `*.gradle.kts`, the YAML files under `.github` and the Kotlin files under `build-logic/src` for the long command line option (with one or two dashes) with any value but `strict`, `-F` with `off` or `lenient`, and the system property with any value but `strict`; it scans every `gradle.properties` for that property; and it scans `*.gradle`, `*.gradle.kts` and the Kotlin under `build-logic/src` for the calls and settings that disable the verification or change its mode. It does not scan Java and Groovy sources, `buildSrc`, YAML outside `.github`, other kinds of files, the version control, IDE and tool directories, or the directories named `build` outside `.github`, `scripts` and `src`. It does not see the home directory, the environment, values built at run time, escaped property names, or `-F` with its value on the next line of a YAML block.
- Since Task 12.10, it reads a line of a build file that ends with a comma together with the next one; a call split in another way is not read whole.
