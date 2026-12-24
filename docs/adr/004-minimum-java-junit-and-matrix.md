# ADR-004: Minimum Java per module, JUnit 5 vs 6 and CI matrix
Status: Accepted
Date: 2026-12-11

## Context / question
DM-4 (PLAN §14, **DECIDED**) chooses JUnit Jupiter 5.14.x over 6.1.x. DM-5 (**DECIDED**) fixes Java 11 for the bytecode of `smart-cache-jackson2` (and of `smart-cache-gson` when it arrives in 0.2.0). This ADR records those decisions and checks the runtime Java requirement of JUnit in the project's user guide.

The question is: which version of Java do JUnit 5.14.x and JUnit 6.1.x need to run the tests?

## Alternatives evaluated (≥ 2) and criteria
Criteria: that the tests can run on each JDK of the matrix (11, 17 and 21), stable version available and cost of the CI matrix.

A. **JUnit Jupiter 5.14.x (decided).** According to the guide, it requires Java 8 or higher at runtime. It allows running the tests on JDK 11, 17 and 21.

B. **JUnit Jupiter 6.1.x (discarded).** According to the guide, it requires Java 17 or higher at runtime. It would leave JDK 11 without test execution coverage (DM-4).

## Method
Sources of the decision: PLAN §14, DM-4 **DECIDED** (5.14.x, decided by the maintainer) and DM-5 **DECIDED** (Java 11 for jackson2).

External check, queried on 2026-12-11 (local date): reading of the JUnit user guide with `curl -sL`, versions 6.1.3 (https://docs.junit.org/6.1.3/overview.html) and 5.14.5 (https://docs.junit.org/5.14.5/overview.html).

Environment: macOS, the system's `curl`.

## Result
- JUnit 6.1.3 guide: «JUnit requires Java 17 (or higher) at runtime.» Confirms the premise of DM-4 for 6.1.x.
- JUnit 5.14.5 guide: «JUnit 5 requires Java 8 (or higher) at runtime.» The 5.14.1, 5.14.2 and 5.14.3 guides say the same.
- Consequence for the JDK 11/17/21 matrix of DM-4: JUnit 5.14.x can run on JDK 11; JUnit 6.1.x cannot run on JDK 11.
- Sources cited in the Method: `docs.junit.org` has been on the AT-OS10 list for `.md` since 2026-12-11 (the maintainer's decision, note of AT-OS10).

## Decision and consequences (affected sections of PLAN.md)
1. JUnit Jupiter 5.14.x (DM-4). The CI matrix is JDK 11, 17 and 21, for the only module `smart-cache` (AT-OS08, DM-4).
2. Java 11 for the bytecode of `smart-cache`, the only module (AT-M09, DM-5); the tests run on JDK 11, 17 and 21.
3. Accepted on 2026-12-11, with the Method complete and reproducible.
