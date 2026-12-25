#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Checks AT-OS17 (ciRunsGovernanceScripts): the `ci` job of ci.yml runs
# the governance scripts and no step of the workflow tolerates failures.
#
# Limitation: it is a textual check of the file, not a YAML parser.
#
# Usage: scripts/check-ci-governance.sh [path/to/ci.yml]

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
CI="${1:-$REPO/.github/workflows/ci.yml}"
fail=0

err() {
  echo "ERROR: $1" >&2
  fail=1
}

if [ ! -f "$CI" ]; then
  echo "ERROR: $CI does not exist" >&2
  exit 1
fi

grep -q '^  ci:' "$CI" || err "the ci job is missing"
grep -q 'scripts/check-gradle-verification.sh' "$CI" || err "ci does not run scripts/check-gradle-verification.sh"
grep -q 'scripts/check-oss-docs.sh' "$CI" || err "ci does not run scripts/check-oss-docs.sh"
grep -q 'scripts/test/' "$CI" || err "ci does not run scripts/test/*"
if grep -q 'continue-on-error' "$CI"; then
  err "ci contains continue-on-error: a failure would not fail the job"
fi

if [ "$fail" -eq 0 ]; then
  echo "CI governance checks: OK"
fi
exit "$fail"
