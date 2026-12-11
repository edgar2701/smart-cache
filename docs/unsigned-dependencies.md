# Dependencies without a published PGP signature

Gradle dependency verification runs with `verify-signatures=true` (see `gradle/verification-metadata.xml` and ADR-027). Every artifact listed below has no published `.asc` signature, so Gradle accepts it by its SHA-256 entry only. The reason for each entry is the absence of a signature in the repository that serves it.

Last checked: 2026-12-11.

## Method

For each artifact, a `HEAD` request was sent for `<artifact>.asc` in Maven Central and in the Gradle Plugin Portal, using the canonical file name `<name>-<version>.<extension>`. Each row below returned a status other than 200 in both repositories. The check is repeated whenever the verification metadata is regenerated.

Artifacts whose file name in the metadata differs from the canonical name were rechecked with the canonical name. Those with a published `.asc` are not listed here.

## Unsigned artifacts

| Coordinate | Artifacts | Reason |
|---|---|---|
| `aopalliance:aopalliance:1.0` | `aopalliance-1.0.jar`, `aopalliance-1.0.pom` | No `.asc` published in Maven Central (2026-12-11). Transitive dependency. |
| `javax.inject:javax.inject:1` | `javax.inject-1.jar`, `javax.inject-1.pom` | No `.asc` published in Maven Central (2026-12-11). Transitive dependency. |
| `org.cyclonedx:cyclonedx-gradle-plugin:3.6.1` | `cyclonedx-gradle-plugin-3.6.1.jar`, `cyclonedx-gradle-plugin-3.6.1.module` | No `.asc` published in Maven Central or the Gradle Plugin Portal (2026-12-11). Implementation artifact of the CycloneDX plugin (`org.cyclonedx.bom`, DM-42). |
| `org.cyclonedx.bom:org.cyclonedx.bom.gradle.plugin:3.6.1` | `org.cyclonedx.bom.gradle.plugin-3.6.1.pom` | No `.asc` published in the Gradle Plugin Portal (2026-12-11). Plugin marker artifact. |
| `org.sonatype.oss:oss-parent:7` | `oss-parent-7.pom` | No `.asc` published in Maven Central (2026-12-11). Parent POM. |

## Review

Any change to this list needs a new check and an update of `gradle/verification-metadata.xml`. An artifact that starts to publish a `.asc` must be removed from this list and verified by signature as well.
