# Contributing to smart-cache

Thank you for your interest in smart-cache. This document explains how to propose a change and what the project requires for every commit.

## Before you start

- Read [PLAN.md](PLAN.md). It is the design plan, and it defines the task IDs (`T-x.y`) used in commit messages.
- For a bug or a feature idea, open an issue with the matching template first.
- For a defect in the plan itself, use the *plan defect* issue template. It asks for the cited section.
- Report security problems privately, as described in [SECURITY.md](SECURITY.md). Do not open a public issue for them.

## Developer Certificate of Origin (DCO)

smart-cache uses the [Developer Certificate of Origin 1.1](https://developercertificate.org/). By signing off a commit you certify that you wrote the change, or that you have the right to submit it under the Apache-2.0 license of this project.

Every commit must contain a `Signed-off-by` trailer with your name and email address:

```
Signed-off-by: Your Name <ID+USERNAME@users.noreply.github.com>
```

Git adds the trailer when you pass `-s` (`--signoff`):

```
git commit -s -m "docs(oss): explain DCO [T-0.3]"
```

### Using a privacy email address

Use the GitHub no-reply address for your account in commits. It has the form `ID+USERNAME@users.noreply.github.com`, and GitHub shows it in *Settings → Emails* when *Keep my email addresses private* is enabled. Set it for this repository with:

```
git config user.email "ID+USERNAME@users.noreply.github.com"
```

### Fixing a missing sign-off

If a commit lacks `Signed-off-by`:

- **Last commit only:** amend it with the sign-off added:

  ```
  git commit --amend -s --no-edit
  ```

- **Several commits:** rebase them onto the base branch and add the sign-off to each one:

  ```
  git rebase --signoff origin/develop
  ```

  Then push the branch again with `git push --force-with-lease`. Only force-push your own branch, and never a branch that other people are working on.

### Status of the DCO check

The DCO check is not yet a required status check on this repository. Until it is, maintainers verify the `Signed-off-by` trailer of every commit by hand before merging (see [MAINTAINERS.md](MAINTAINERS.md)). Please sign off your commits anyway.

The project plans to use the DCO2 app as its check. How it behaves with GitHub no-reply addresses is still being verified, so the no-reply recommendation above may change once that check is in place.

## Workflow

1. Create a branch from `develop`.
2. Make a focused change. Each pull request should implement one task from PLAN.md.
3. Use Conventional Commits with the task ID: `<type>(<module>): <summary> [T-x.y]`.
4. Open a pull request against `develop`. The pull request template lists the definition of done; complete every item.
5. Wait for the `ci` check to pass. Maintainers merge with squash merge, and the final commit message keeps the `Signed-off-by` trailer.

`main` does not receive merges during development.

## Local checks

Run these before you open a pull request:

- `./gradlew check`: runs the Spotless format check (ktlint) and the tests of each module.
- `./gradlew spotlessApply`: formats the Kotlin sources and the Gradle scripts with ktlint.
- `./gradlew -p build-logic test`: runs the tests of the build checks.
- `./gradlew verifyRedIsRed verifyNoRedLeft`: runs the RED tests (the `*Red` tasks) and checks that each one fails
  only on the `TODO` of its owner or of a task it depends on. With no RED test, both pass (PLAN §9.3).
- `scripts/check-traceability.sh`: checks that every requirement, test, owner and dependency agrees across
  `PLAN.md`, `ACCEPTANCE-TESTS.md`, `TRACEABILITY.md` and the code (PLAN T-0.7).
- `FLAKY_CHECK_RUNS=<n> scripts/flaky-check.sh <command>`: repeats a command (200 runs by default) to catch flaky
  tests (PLAN §9.2).
- `for t in scripts/test/*.sh; do bash "$t"; done`: runs the tests of the repository scripts. The scripts
  themselves are in `scripts/`.
- `./gradlew checkKotlinAbi`: checks the public API against its dump. It is not part of `check` until the
  first dump exists (PLAN T-R.1).

CI runs the governance scripts today (AT-OS17) and the tests of `scripts/test/`. `check-traceability.sh`, the RED
checks and the Gradle checks join CI with the full pipeline (PLAN T-0.9).

## Code and license

- Every source file starts with an `SPDX-License-Identifier: Apache-2.0` header.
- Public API documentation (KDoc and Javadoc) is written in English.
- Do not commit secrets, credentials, personal data or local file paths.

## Code of conduct

Participation is governed by the [Code of Conduct](CODE_OF_CONDUCT.md).
