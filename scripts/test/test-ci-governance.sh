#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests scripts/check-ci-governance.sh (AT-OS17). The repo must pass and each
# negative fixture must fail. The fixtures are generated in a temporary
# directory and are not versioned.
#
# Usage: scripts/test/test-ci-governance.sh

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
CHECK="$REPO/scripts/check-ci-governance.sh"
CI="$REPO/.github/workflows/ci.yml"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

total=0
failed=0

report() { # name result
  total=$((total + 1))
  if [ "$2" = "OK" ]; then
    echo "OK     $1"
  else
    echo "FAIL  $1"
    failed=$((failed + 1))
  fi
}

# expect_pass NAME FILE: the check must exit with 0
expect_pass() {
  if bash "$CHECK" "$2" >/dev/null 2>&1; then report "$1" OK; else report "$1" FAIL; fi
}

# expect_fail NAME FILE: the check must exit with a non-zero status
expect_fail() {
  if bash "$CHECK" "$2" >/dev/null 2>&1; then report "$1" FAIL; else report "$1" OK; fi
}

expect_pass repo_passes "$CI"

# NEG 1: without any line that mentions scripts/ (the governance steps do not exist)
grep -v 'scripts/' "$CI" > "$WORK/no-steps.yml"
expect_fail AT-OS17_neg_no_steps "$WORK/no-steps.yml"

# NEG 2: continue-on-error in the job (a failure does not fail it)
awk '{print} /runs-on:/{print "    continue-on-error: true"}' "$CI" > "$WORK/tolerant.yml"
expect_fail AT-OS17_neg_continue_on_error "$WORK/tolerant.yml"

# NEG 3: the job is no longer named ci
sed 's/^  ci:/  other:/' "$CI" > "$WORK/no-ci-job.yml"
expect_fail AT-OS17_neg_no_ci_job "$WORK/no-ci-job.yml"

echo "----"
echo "Cases: $total, OK: $((total - failed)), FAIL: $failed"
[ "$failed" -eq 0 ]
