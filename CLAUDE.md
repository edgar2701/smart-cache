# smart-cache: rules for agents

`PLAN.md` is the single source of truth: scope (§1), contract (§2 and §3), decisions (§4) and tasks (§5 and §7). This file only says how to work.

## Scope

- Do only what the task asks. What §1 leaves out is not added, even if it looks useful.
- If the plan contradicts itself or lacks a datum, choose the simplest thing that satisfies §2 and §3, correct `PLAN.md` in the same branch and say so in the summary. If it changes the scope, the public API or a guarantee of §3.3, stop and ask Edgar.
- `PLAN.md` is edited in place: no versions, no parallel documents and no change sections.
- The previous code is consulted with `git show 71f5797:<path>`. It is guidance, not contract.

## Git

- One branch per task: `t-<number>/<short-name>`. Never work on `main` or on `develop`.
- Local commits without asking, with `git commit -s`, in the format `type(scope): summary [Task N]`. No tool attribution lines and no model names.
- **Only with Edgar's permission, every time:** `push`, opening or merging a PR, commenting on or opening an *issue* on GitHub and deleting branches. One authorization does not cover the next one.
- **Only Edgar:** publishing (to Maven Central or to another repository), making the repository public and creating tags. No agent does it.
- PRs go to `develop`, with *squash*. The only exception is the final PR `develop` → `main`, with Edgar's permission (`docs/publishing.md`).
- Work in this same directory, without a *worktree*. Of `.claude/`, only `agents/cache-consistency-reviewer.md` is versioned.

## Cycle of each task

1. **Write.** An agent implements: first the tests, and watch them fail, then the code.
2. **Review.** The task reviewer and the specialists in the table, read-only and without seeing each other's conclusions.
3. **Fix.** Critical and Important findings (in ECC, CRITICAL and HIGH) go back to whoever implemented, and it is reviewed again; Minor ones (in ECC, MEDIUM and LOW) do not open rounds. At most 5 rounds; the last two, with a new agent and a more capable model.
4. **Approve.** A task is approved without Critical or Important findings (in ECC, CRITICAL and HIGH). Minor ones do not open rounds: only those that affect a future task are noted in `PLAN.md`, inside that task; the rest are mentioned in the summary. It is approved when no reviewer holds a Critical or Important finding and the commands below pass. If after 5 rounds any remains, the task is **not** approved: stop and explain it.
5. **Stop.** Summarize in Spanish and briefly: what was done, tests and result, decisions taken, pending minor findings. Do not start the next task until Edgar says so.

| Task | Specialists, besides the task reviewer |
|---|---|
| 1 | None |
| 2 | `cache-consistency-reviewer`, `ecc:kotlin-reviewer` |
| 3 | `ecc:kotlin-reviewer` |
| 4 | `cache-consistency-reviewer`, `ecc:security-reviewer` |
| 5 | `cache-consistency-reviewer`, `ecc:silent-failure-hunter` |
| 6 | `cache-consistency-reviewer`, `ecc:silent-failure-hunter` |
| 6.1 | `cache-consistency-reviewer`, `ecc:silent-failure-hunter` |
| 7 | `cache-consistency-reviewer`, `ecc:java-reviewer` |
| 8 | None |
| 9 | `ecc:security-reviewer` |
| 9.1 | `cache-consistency-reviewer`, `ecc:silent-failure-hunter` |

If compilation fails and the reason is not obvious, `ecc:kotlin-build-resolver`. From `ecc:kotlin-reviewer` and `ecc:java-reviewer`, findings about Android, Compose, Spring or Quarkus are discarded: this is a JVM library.

Models: Sonnet to implement and review; Opus for `cache-consistency-reviewer`, for rounds 4 and 5 and to implement tasks 5 and 6. Always state the model when launching an agent. Only one agent writes at a time.

## Commands

```bash
./gradlew spotlessApply
./gradlew build
./gradlew updateKotlinAbi      # only if the public API changed; review the diff of the dump
./gradlew checkKotlinAbi
./gradlew valkeyTest           # requires Docker running; without it, it fails, it is not skipped
./gradlew functionalTest       # requires Docker running; without it, it fails, it is not skipped
./gradlew -p build-logic cleanTest test
(for f in scripts/check-*.sh scripts/test/*.sh; do bash "$f" || exit 1; done)
```

Do not declare that something passes without having run it on that state of the code. An `UP-TO-DATE` task proves nothing.

## Code and tests

- Java 11 bytecode, explicit API and the `SPDX-License-Identifier: Apache-2.0` header in each source. Everything versioned is written in English: code, KDoc, README, examples, the plan and the ADRs. Summaries to the maintainer are in Spanish.
- Everything that is not in §2 is `internal`. No GLIDE, Caffeine or kotlinx.serialization type appears in the public API.
- Neither logs nor exceptions contain keys, values or passwords.
- A new dependency that is not in `PLAN.md` is consulted with Edgar.
- Timing tests with `runTest` and a `Ticker` derived from its scheduler. No `sleep`, no `yield()` to synchronize and no repeating a test until it passes.
- In `runTest`, a child `async` that fails makes the test fail even if it is caught in `await()`: use `runCatching` inside the `async`.
- A test is not weakened or deleted so that the build passes.
- Do not commit secrets, personal email addresses or local paths.
- No agent opens, reads, copies or modifies `~/.gradle/gradle.properties` or private GPG keys (`~/.gnupg`). Signing tests use a throwaway key in a temporary `GNUPGHOME`.
