# ADR-009: Approval of kotlinx-coroutines-test (DM-2)
Status: Accepted
Date: 2026-12-11

## Context / question
DM-2 (PLAN §14) asks whether `org.jetbrains.kotlinx:kotlinx-coroutines-test` is added as a test dependency. The maintainer approved it on 2026-11-23. This ADR records that approval and checks on Maven Central that the artifact exists and which stable version the search returns.

The question is: does `kotlinx-coroutines-test` exist on Maven Central and what is its most recent stable version? This ADR does not fix any version: T-0.5 fixes it in `gradle/libs.versions.toml`.

## Alternatives evaluated (≥ 2) and criteria
Criteria: official publication on Maven Central, maintenance by the same project as `kotlinx-coroutines`, and cost of maintaining own code.

A. **Use `org.jetbrains.kotlinx:kotlinx-coroutines-test` as a test dependency (approved).** Artifact of the same group as `kotlinx-coroutines`, published on Maven Central. There is no own code to maintain. Cost: one more test dependency.

B. **Own `Scheduler` port.** Discarded (PLAN §14, DM-2, D-25). Cost: own test code to maintain, instead of an official library.

## Method
Source of the decision: PLAN §14, DM-2 **DECIDED**, approved by the maintainer on 2026-11-23.

External check, queried on 2026-12-11 (local date):
```
curl -s 'https://search.maven.org/solrsearch/select?q=g:org.jetbrains.kotlinx+AND+a:kotlinx-coroutines-test&rows=1&wt=json'
```
Page of the artifact on Maven Central: https://central.sonatype.com/artifact/org.jetbrains.kotlinx/kotlinx-coroutines-test

Environment: macOS, the system's `curl`. The first call to the search API did not connect (HTTP 000); the third returned HTTP 200. It was repeated until there was a response.

## Result
- The search returns `numFound: 1` for `g:org.jetbrains.kotlinx` and `a:kotlinx-coroutines-test`: the artifact exists on Maven Central.
- `latestVersion` returned by the search: **1.10.2**.
- The page of the artifact on Maven Central (queried the same day) lists **1.11.0** as the highest stable version, and the repository's version index also includes it.
- Discrepancy: the search API and the repository do not give the same most recent version. It is not resolved in this ADR. T-0.5 must check it in the repository at the moment of fixing the version.

## Decision and consequences (affected sections of PLAN.md)
1. `org.jetbrains.kotlinx:kotlinx-coroutines-test` is approved as a test dependency (DM-2). No own `Scheduler` port is implemented (D-25).
2. T-0.5 fixes the version in `gradle/libs.versions.toml`, with the date of the query (§11, T-0.5; test dependencies of §9.1). This ADR fixes no version. T-0.5 must resolve the 1.10.2 / 1.11.0 discrepancy before fixing it.
