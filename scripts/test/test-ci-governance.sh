#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests scripts/check-ci-governance.sh (AT-OS17). El repo debe pasar y cada
# fixture negativo debe fallar. Los fixtures se generan en un directorio
# temporal y no se versionan.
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
    echo "FALLO  $1"
    failed=$((failed + 1))
  fi
}

# expect_pass NAME FILE: el check debe salir con 0
expect_pass() {
  if bash "$CHECK" "$2" >/dev/null 2>&1; then report "$1" OK; else report "$1" FALLO; fi
}

# expect_fail NAME FILE: el check debe salir distinto de 0
expect_fail() {
  if bash "$CHECK" "$2" >/dev/null 2>&1; then report "$1" FALLO; else report "$1" OK; fi
}

expect_pass repo_passes "$CI"

# NEG 1: sin ninguna línea que mencione scripts/ (los pasos de gobernanza no existen)
grep -v 'scripts/' "$CI" > "$WORK/sin-pasos.yml"
expect_fail AT-OS17_neg_sin_pasos "$WORK/sin-pasos.yml"

# NEG 2: continue-on-error en el job (un fallo no lo tumba)
awk '{print} /runs-on:/{print "    continue-on-error: true"}' "$CI" > "$WORK/tolerante.yml"
expect_fail AT-OS17_neg_continue_on_error "$WORK/tolerante.yml"

# NEG 3: el job ya no se llama ci
sed 's/^  ci:/  otro:/' "$CI" > "$WORK/sin-job-ci.yml"
expect_fail AT-OS17_neg_sin_job_ci "$WORK/sin-job-ci.yml"

echo "----"
echo "Cases: $total, OK: $((total - failed)), FALLO: $failed"
[ "$failed" -eq 0 ]
