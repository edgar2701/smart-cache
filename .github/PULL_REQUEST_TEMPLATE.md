## Task

Task number and name (PLAN.md section 5):

## Summary

<!-- What this pull request changes, and why. -->

## Done when (PLAN.md section 5)

- [ ] 1. The branch is `t-<number>/<name>` and the diff only touches what the task describes. If PLAN.md lacked a datum or contradicted itself, it is corrected in this pull request.
- [ ] 2. The tests of the task were written before the code, and the tests and `./gradlew build` pass.
- [ ] 3. The ABI dump is up to date: if the public API changed, `./gradlew updateKotlinAbi` was run and its diff was reviewed.
- [ ] 4. `scripts/check-*.sh`, `scripts/test/*.sh` and `./gradlew -p build-logic cleanTest test` pass.
- [ ] 5. Every commit carries `Signed-off-by` (DCO), and the `DCO` check is green (until it is required, the maintainer verifies the trailers by hand, see MAINTAINERS.md).
