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
- PRs go to `develop`, with *squash*. `develop` reaches `main` through the release branch of `docs/publishing.md`, not through a direct PR, with Edgar's permission.
- Work in this same directory, without a *worktree*. Of `.claude/`, only `agents/cache-consistency-reviewer.md` is versioned.

## Cycle of each task

1. **Write.** `probador` writes the tests first and the orchestrator checks that they fail; then `implementador` writes the code and the orchestrator checks that they pass. Text-only work goes to `redactor`, and the orchestrator verifies it.
2. **Review.** `ecc:code-reviewer` and the other reviewers in the table that apply, read-only and without seeing each other's conclusions.
3. **Fix.** Critical and Important findings (in ECC, CRITICAL and HIGH) go back to the agent that wrote the affected part (`probador`, `implementador` or `redactor`), and it is reviewed again; Minor ones (in ECC, MEDIUM and LOW) do not open rounds. At most 5 rounds; the last two, with a new agent and a more capable model.
4. **Approve.** A task is approved without Critical or Important findings (in ECC, CRITICAL and HIGH). Minor ones do not open rounds: only those that affect a future task are noted in `PLAN.md`, inside that task; the rest are mentioned in the summary. It is approved when no reviewer holds a Critical or Important finding and the commands below pass. If after 5 rounds any remains, the task is **not** approved: stop and explain it.
5. **Stop.** Summarize in Spanish and briefly: what was done, tests and result, decisions taken, pending minor findings. Do not start the next task until Edgar says so.

| Agent | When |
|---|---|
| `implementador` | Production code. |
| `probador` | Tests. |
| `redactor` | Text: documentation, comments, translation, format. |
| `ecc:code-reviewer` (task reviewer) | Whenever there is code. |
| `cache-consistency-reviewer` | Only if cache logic changes. |
| `ecc:security-reviewer` | Only if credentials, permissions, dependencies or publishing change. |
| Any other specialist | Only if Edgar asks for it. |

Text-only tasks need only `redactor` and the orchestrator's verification. From `ecc:kotlin-reviewer` and `ecc:java-reviewer`, findings about Android, Compose, Spring or Quarkus are discarded: this is a JVM library. The ECC plugin and the agents are not uninstalled or deleted.

Models: the orchestrator is Opus 5.6; `implementador` and `probador` Sonnet 5.6; `redactor` Haiku 5.5; `ecc:code-reviewer` and `ecc:security-reviewer` Sonnet; `cache-consistency-reviewer` Opus; in rounds 4 and 5, Opus. Always state the model when launching an agent. Only one agent writes at a time.

## Commands

```bash
./gradlew spotlessApply
./gradlew build --rerun-tasks  # without it, or with --rerun, the tests can be UP-TO-DATE and not run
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
- Only `probador` creates or changes tests; tests are never deleted, disabled or relaxed to make them pass.
- When in doubt about a test, `PLAN.md` decides; if it does not settle it, ask Edgar.
- Do not push secrets, personal email addresses or local paths.
- No agent opens, reads, copies or modifies `~/.gradle/gradle.properties` or private GPG keys (`~/.gnupg`). Signing tests use a throwaway key in a temporary `GNUPGHOME`.
