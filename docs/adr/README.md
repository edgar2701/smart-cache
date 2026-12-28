# Decision records (ADR)

Index of ADRs. A new ADR is created in the task that makes the decision, with status **Proposed**, and moves to **Accepted** when the task closes. PLAN.md is the source of truth for the scope and the contract.

The sections that the ADRs cite as "PLAN §…" are those of the previous plan (`git show 71f5797:PLAN.md`), except where they name the current one. Some numbers do not exist today (§10, §11, §14, §0.12), and others exist with another content (§3 in ADR-000).

| ADR | Subject | Status |
|---|---|---|
| [ADR-000](000-name-and-collisions.md) | Project name and known collisions | Accepted |
| [ADR-004](004-minimum-java-junit-and-matrix.md) | Minimum Java per module, JUnit 5 vs 6 and CI matrix | Accepted |
| [ADR-007](007-modularity-and-build-checks.md) | Repository build checks (a single module) | Accepted |
| [ADR-009](009-approval-kotlinx-coroutines-test.md) | Approval of kotlinx-coroutines-test (DM-2) | Accepted |
| [ADR-010](010-build-tools.md) | Build tools (DM-3 and DM-42) | Accepted |
| [ADR-014](014-nominative-use-of-valkey.md) | Nominative use of "Valkey" in artifacts | Accepted |
| [ADR-027](027-gradle-dependency-verification.md) | Gradle dependency verification (SHA-256 only) | Accepted |
| [ADR-031](031-g0-exception-private-repo.md) | Temporary exception to G0 while the repository is private | Accepted |
| [ADR-032](032-acceptance-valkey-glide-2-6-0.md) | Acceptance of io.valkey:valkey-glide 2.6.0 in the dependency verification | Accepted |
