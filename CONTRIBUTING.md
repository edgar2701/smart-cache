# Contributing to smart-cache

Thank you for your interest in smart-cache. This document explains how to propose a change and what the project requires for every commit.

## Before you start

- Read [PLAN.md](PLAN.md). It is the only plan: scope, contract, decisions and the tasks (sections 5 and 7) that commit messages cite as `[Task N]`.
- For a bug or a feature idea, open an issue with the matching template first. A new idea is noted in an issue; it does not enter the plan by itself.
- Report security problems privately, as described in [SECURITY.md](SECURITY.md). Do not open a public issue for them.

## Developer Certificate of Origin (DCO)

smart-cache uses the [Developer Certificate of Origin 1.1](https://developercertificate.org/). By signing off a commit you certify that you wrote the change, or that you have the right to submit it under the Apache-2.0 license of this project.

Every commit must contain a `Signed-off-by` trailer with your name and email address:

```
Signed-off-by: Your Name <ID+USERNAME@users.noreply.github.com>
```

Git adds the trailer when you pass `-s` (`--signoff`):

```
git commit -s -m "docs(oss): explain DCO [Task 1]"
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

The `DCO` check, run by the DCO2 app, is a required status check on `main`: a pull request to `main` cannot be merged until it passes. On pull requests to `develop` the check also runs, and maintainers wait for it before merging (see [MAINTAINERS.md](MAINTAINERS.md)). It accepts commits authored and signed off with a GitHub no-reply address.

## Workflow

1. Create a branch from `develop`: `t-<number>/<short-name>`.
2. Make a focused change. Each pull request implements one task from PLAN.md.
3. Use Conventional Commits with the task: `<type>(<scope>): <summary> [Task N]`.
4. Open a pull request against `develop`. The pull request template lists the criteria of PLAN.md section 5; complete every item.
5. Wait for the `ci` check to pass. Maintainers merge with squash merge, and the final commit message keeps the `Signed-off-by` trailer.

`main` does not receive merges during development. At release time it receives a single pull request, merged with squash, from a release branch that starts at `main` and carries the exact content of `develop`. The steps are in [docs/publishing.md](docs/publishing.md).

## Local checks

Run these before you open a pull request:

- `./gradlew spotlessApply`: formats the Kotlin sources and the Gradle scripts with ktlint.
- `./gradlew build`: compiles, runs the tests, the Spotless format check and the ABI check (`checkKotlinAbi`).
- `./gradlew updateKotlinAbi`: rewrites the API dump when the public API changed. Review the diff of the dump.
- `./gradlew -p build-logic cleanTest test`: runs the tests of the repository checks (SPDX headers, CI workflows,
  repository hygiene, bytecode level). The task compiles the module first, because one of them reads its classes.
- `./gradlew valkeyTest`: runs the tests against a real Valkey, standalone and cluster, in Docker (image pinned by
  digest). It needs a running Docker daemon and fails without it; it is not part of `build`.
- `./gradlew functionalTest`: runs two instances of a small service, as separate Java processes, against a real Valkey in
  Docker and a fake HTTP API. Same requirements as `valkeyTest`.
- `for s in scripts/check-*.sh; do bash "$s"; done`: runs the governance checks.
- `for t in scripts/test/*.sh; do bash "$t"; done`: runs the tests of those checks.

CI runs `./gradlew build` on JDK 11, 17 and 21, `./gradlew valkeyTest` and `./gradlew functionalTest` in the `valkey` job,
and the build-logic tests and the scripts in the `ci` job, on pull requests and on pushes to `develop`.

## Code and license

- Every source file starts with an `SPDX-License-Identifier: Apache-2.0` header.
- Public API documentation (KDoc and Javadoc) is written in English.
- Do not commit secrets, credentials, personal data or local file paths.

## Code of conduct

Participation is governed by the [Code of Conduct](CODE_OF_CONDUCT.md).
