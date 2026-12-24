# ADR-031: Temporary exception to G0 while the repository is private
Status: Accepted
Date: 2026-12-10
Scope: T-0.2 (GATE G0) and the tasks that depend on it in a chain (T-0.3 to T-0.9). It changes no decision of PLAN §14 nor the shape of the protection of `main` (ADR-008).

## Context / question
G0 (PLAN §11, T-0.2) requires the ruleset of `main` (§2), the `DCO` check and the `ci` check as required, and the verification of §2 with `scripts/verify-repo-protection.sh`. According to §11, T-0.3 to T-0.9 depend on T-0.2 in a chain, so none can start while G0 is not met.

The repository is private and is on a personal account with a free plan. The plan states that it is private during development and is made public only when opening the final PR `develop` → `main` (§0.12, point 6). Measured on 2026-12-10, the rulesets API and the `main` protection API return HTTP 403. The maintainer attributes that result to the free plan; the exact cause was not verified separately. While the repository is private, G0 cannot be met with the current plan.

Question: how to move forward with T-0.3 to T-0.9 without meeting G0 during development, without losing the protection before 0.1.0 closes.

## Alternatives evaluated (≥ 2) and criteria
Criteria: economic cost, public exposure of unfinished work, compliance with the plan and risk of merging without review.

A. **Buy a paid plan** that allows rulesets on private repositories. Meets G0 as written. It has an economic cost (not quantified in this ADR) and brings nothing to the project other than the rulesets.

B. **Make the repository public now.** Allows rulesets and DCO on the free plan. It exposes the design phase too early and contradicts §0.12, point 6, which reserves publication for the final PR for the external reviewer.

C. **Documented exception** (this ADR): advance T-0.3 to T-0.9 on `develop` with compensating process controls, and meet full G0 before the change to public. Zero cost. The risk is that a `push` to `develop` is not technically blocked during development; it is mitigated with the controls of the decision section.

**Chosen: C**, by decision of the maintainer (2026-12-10).

## Method
Commands run on 2026-12-10 against the private repository (`<owner>/<repo>` = owner and name of the repository):
```
gh api -i repos/<owner>/<repo>/rulesets                  → HTTP 403
gh api -i repos/<owner>/<repo>/branches/main/protection  → HTTP 403
```
Environment: macOS, `gh` CLI authenticated with the maintainer's account, free plan. No hostnames, paths or personal data.

## Result
- Both queries return 403: G0 cannot be met on the private repository with the current plan.
- According to PLAN §11, T-0.3 to T-0.9 depend on T-0.2; the exception only affects that dependency for those tasks.

## Decision and consequences (affected sections of PLAN.md)
1. **Exception.** While the repository is private, T-0.3 to T-0.9 may run without T-0.2 being closed. It is an exception to `Depende = T-0.2` of §11 only for those tasks. No other `Depende` changes.

2. **Pending from T-0.2 until the change to public.** It is done then, in this order: ruleset of `main` and of the `v*` tags (§2); `DCO` check and `ci` check required; merge by squash; secret scanning, push protection, Dependabot alerts, code scanning and private vulnerability reporting, those the plan requires; read-only `GITHUB_TOKEN` and approval of external workflows; the manual checks of `docs/publishing.md` (they replace `scripts/verify-repo-protection.sh`, which does not exist); ADR-006 and ADR-008 in Accepted status; and test (1) of T-0.2, with a test PR merged without bypass and with `ci` and `DCO` blocking until they pass. The account's 2FA is a personal setting that does not depend on the plan and the maintainer confirms it separately. While the repository is private, no GitHub setting is taken as met even if it is active.

3. **Compensating controls** (mandatory in each PR of Phase 0 while the repository is private):
   a. No PR is merged into `main`. Each task PR goes to `develop` with squash (§0.12, point 5).
   b. The maintainer confirms each PR and each merge at the moment (§0.12, point 3, b and c). An earlier approval does not serve for the next.
   c. `ci` must be green before merging. The reviewer checks it on the PR.
   d. DCO: each commit of the PR must carry `Signed-off-by`. The reviewer checks it with:
      ```
      git rev-list origin/develop..HEAD | while read -r c; do git show -s --format=%B "$c" | grep -q '^Signed-off-by: ' || echo "MISSING DCO: $c"; done
      ```
      No output = correct. It replaces the DCO part of point 9 of §0.10 until the `DCO` check is required.
   e. Email addresses: `git log --format='%ae %ce' origin/develop..HEAD` may only show `@users.noreply.github.com` in author and committer, except GitHub's noreply identity in the committer of the squashes GitHub makes from the web (amendment 2026-12-11; criterion of T-0.1 and AT-OS10).
   f. No force-push to `develop` or to a branch that already has an open PR.
   g. By instruction of the maintainer (2026-12-10), the confirmation of each local commit of §0.12, point 3 a, is replaced by the confirmation of each PR (point 3 b). The local commits on the task branch are made by the orchestrator.

4. **Change to public.** Before the final PR `develop` → `main`, the maintainer completes T-0.2. G0 is taken as met only when those manual checks give the expected result on the public repository and test (1) is documented. The final PR is not merged before that.

5. **Limits.** S-1 and S-2 keep their `Depende` on T-0.2 and do not start until G0 is met or until a later ADR changes it. T-R.1 (depends on T-0.9) is not affected by this exception.

6. **Accepted risk.** While the repository is private, a direct `push` to `develop` or to `main` is not technically blocked. The process of decision 3 prevents it.

7. **Review.** This ADR is **Accepted** since 2026-12-10, by decision of the maintainer. The PRs of T-0.3 to T-0.9 may be opened from the merge of this ADR into `develop`.

## Amendment 2026-12-11: recorded incidents
The decision does not change. The incidents that the external audit found in T-0.1 to T-0.5 are recorded, without rewriting history.

1. **Direct commits on `develop` without a PR** (R-68). `115c8cc` and `86d2d51` (CI of T-0.1) and `cf8fd47` and `5b0bdd9` (PLAN §0.12, branches and visibility). PR #1 was closed without merging. T-0.1 allowed only one direct push (the initial commit). Status: open incident; it is reviewed in the final PR `develop` → `main` and before the change to public.
2. **Committer email address** (R-69). Squashes from the web leave GitHub's noreply identity. It is accepted as a platform exception (point 3e). Status: amendment approved; still to be executed in T-0.9.
3. **Control 3c without effect** (R-67). `ci.yml` only runs an `echo`, so "ci green" verifies nothing. Corrected in T-0.6: `ci.yml` runs the governance scripts (AT-OS17).
4. **Deferrals of ADR-027** to T-0.6 (R-64, R-65, R-66, R-28). They stay in PLAN §11, row T-0.6.

The `plan-defect` issues (§0.11) of these deviations are not yet open: they require the maintainer's confirmation at the moment (§0.12, point 3).

## Change to public (2026-12-24)
The repository is public. ADR-006 and ADR-008, which decision 2 names, belonged to the previous plan and no longer exist.

Checked with the commands of `docs/publishing.md` (step 5):
- Ruleset of `main`: mandatory PR with 0 approvals; `ci` and `DCO` required; *squash* only; no *force push*, deletion or *bypass*.
- Ruleset of the `v*` tags: no update or deletion and no *bypass*.
- Repository: *squash merging* only.
- Private vulnerability reporting, Dependabot alerts, secret scanning and push protection active.
- Read-only `GITHUB_TOKEN` and approval of the workflows of all external collaborators.
- Code scanning with the `codeql` job of `ci.yml`; the *default setup* is not configured.
- The maintainer confirms the account's 2FA.

Before this protection was activated, `main` received two PRs from `develop` merged with a *merge commit* (#46 and #58). Test (1) of T-0.2 is done with the first PR to `main` after this note: `ci` and `DCO` must block the merge until they pass, without *bypass*.
