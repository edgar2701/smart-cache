# Maintainers

## Current maintainer

| Name | Public contact |
|---|---|
| Edgar (`@edgar2701`) | GitHub: [@edgar2701](https://github.com/edgar2701). Use GitHub issues for project questions and [SECURITY.md](SECURITY.md) for vulnerabilities. |

smart-cache currently has a single maintainer. See the review policy below.

## Review policy

- The `main` branch requires a pull request. No approvals are required, and nobody has a bypass. This is decision DM-1, option D.
- The maintainer merges their own pull requests after the `ci` check passes and, once it is a required check, the `DCO` check too (see [CONTRIBUTING.md](CONTRIBUTING.md#status-of-the-dco-check)). Each merge is confirmed at the time it happens.
- Pull requests are squash-merged into `develop`. `main` receives a single pull request from `develop` at release time.
- No external review is performed on the maintainer's code (risk R-8). This is documented in [SECURITY.md](SECURITY.md).

## Emergency procedure: DCO check does not respond

Use this only when the `DCO` check does not report a result and the pull request cannot be merged without it (decision DM-12).

1. Check by hand that every commit of the pull request has a `Signed-off-by` trailer:

   ```
   git rev-list origin/develop..HEAD | while read -r c; do git show -s --format=%B "$c" | grep -q '^Signed-off-by: ' || echo "MISSING DCO: $c"; done
   ```

   No output means every commit is signed off.
2. Temporarily disable the required `DCO` check in the ruleset of the protected branch.
3. Merge the pull request.
4. Re-enable the required `DCO` check on the same day.
5. Record the event in a new ADR in `docs/adr/`, with the date, the pull request number and the result of step 1.

## Emergency release procedure

This procedure is for a security fix or a broken release that cannot wait for the normal flow. It follows task T-11.1 without the release-candidate rehearsal (`rc`).

1. Record the reason and the version in a new ADR in `docs/adr/`.
2. Make sure the tag `vX.Y.Z` points to a commit reachable from `main`.
3. Run the release workflow from the tag, and check its build output.
4. Verify the build provenance attestation with `gh attestation verify`.
5. Publish to Maven Central with the steps of ADR-018.
6. Update [CHANGELOG.md](CHANGELOG.md) and, for a vulnerability, publish the GitHub Security Advisory described in [SECURITY.md](SECURITY.md).
