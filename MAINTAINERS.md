# Maintainers

## Current maintainer

| Name | Public contact |
|---|---|
| Edgar (`@edgar2701`) | GitHub: [@edgar2701](https://github.com/edgar2701). Use GitHub issues for project questions and [SECURITY.md](SECURITY.md) for vulnerabilities. |

smart-cache currently has a single maintainer. See the review policy below.

## Review policy

- The `main` branch requires a pull request. No approvals are required, and nobody has a bypass.
- The maintainer merges their own pull requests after the `ci` check passes and, once it is a required check, the `DCO` check too (see [CONTRIBUTING.md](CONTRIBUTING.md#status-of-the-dco-check)). Each merge is confirmed at the time it happens.
- Pull requests are squash-merged into `develop`. `main` receives a single pull request from `develop` at release time.
- No external review is performed on the maintainer's code (PLAN.md, section 3.4). This is documented in [SECURITY.md](SECURITY.md).

## Emergency procedure: DCO check does not respond

Use this only when the `DCO` check does not report a result and the pull request cannot be merged without it.

1. Check by hand that every commit of the pull request has a `Signed-off-by` trailer:

   ```
   git rev-list origin/develop..HEAD | while read -r c; do git show -s --format=%B "$c" | grep -q '^Signed-off-by: ' || echo "MISSING DCO: $c"; done
   ```

   No output means every commit is signed off.
2. Temporarily disable the required `DCO` check in the ruleset of the protected branch.
3. Merge the pull request.
4. Re-enable the required `DCO` check on the same day.
5. Record the event in a new ADR in `docs/adr/`, with the date, the pull request number and the result of step 1.
