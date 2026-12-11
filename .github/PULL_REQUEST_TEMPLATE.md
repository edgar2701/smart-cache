## Task

Task ID (required in the title as `[T-x.y]`):

## Summary

<!-- What this pull request changes, and why. -->

## Definition of done (PLAN.md section 0.10)

- [ ] 1. The title cites `[T-x.y]`, and the diff only touches what the task describes (plus the documents the task names).
- [ ] 2. Each test listed in the task exists once with its `@Tag("<ID>")`, in the module and source set set by ACCEPTANCE-TESTS.md, without `@Tag("RED")`, and passes in the `ci` job.
- [ ] 3. Each level-B check of the task has its negative fixture `<ID>_neg`, and that fixture makes the check fail.
- [ ] 4. `verifyRedIsRed` and `scripts/check-traceability.sh` are green.
- [ ] 5. The ADRs this task is responsible for are **Aceptado**, with the Método and Resultado sections complete.
- [ ] 6. Every additional criterion in the task row is met.
- [ ] 7. No `TODO("<this task>")` remains in the code.
- [ ] 8. If the public API changed, the ABI dump (`apiDump`) is updated in this pull request.
- [ ] 9. Every commit carries `Signed-off-by` (DCO), and the `DCO` check is green (until it is required, the maintainer verifies the trailers by hand, see MAINTAINERS.md).
