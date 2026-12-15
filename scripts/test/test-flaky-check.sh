#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests scripts/flaky-check.sh (UT-FLAKY, nivel B; PLAN T-0.7, REQ-024). The script runs a command
# FLAKY_CHECK_RUNS times (200 by default) and must exit 0 only when every run passes. Fixtures are built
# at run time in a temporary directory and are never versioned.
#
# Usage: scripts/test/test-flaky-check.sh

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
CHECK="$REPO/scripts/flaky-check.sh"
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

# A command that passes every run.
cat > "$WORK/always-pass.sh" <<'SH'
#!/usr/bin/env bash
exit 0
SH

# A command that fails only on its second run (a counter file in the work directory).
cat > "$WORK/fails-on-run-2.sh" <<SH
#!/usr/bin/env bash
count_file="$WORK/count"
n=\$(( \$(cat "\$count_file" 2>/dev/null || echo 0) + 1 ))
echo "\$n" > "\$count_file"
[ "\$n" -ne 2 ]
SH
chmod +x "$WORK/always-pass.sh" "$WORK/fails-on-run-2.sh"

# expect_run name expected-exit expected-text command... (FLAKY_CHECK_RUNS taken from the environment)
expect_run() {
  local name="$1" want="$2" text="$3"
  shift 3
  local out="$WORK/out.txt"
  rm -f "$WORK/count"
  "$@" > "$out" 2>&1
  local got=$?
  if [ "$want" = "0" ] && [ "$got" -ne 0 ]; then
    report "$name" FAIL
    sed 's/^/    /' "$out" | head -10
  elif [ "$want" != "0" ] && [ "$got" -eq 0 ]; then
    report "$name" FAIL
    echo "    the script passed where it must fail"
  elif [ -n "$text" ] && ! grep -q -F -- "$text" "$out"; then
    report "$name" FAIL
    echo "    expected text not found: $text"
    sed 's/^/    /' "$out" | head -10
  else
    report "$name" OK
  fi
}

# --- All runs pass: exit 0 and the count of runs is reported.
expect_run UT-FLAKY_all_runs_pass 0 "3/3" \
  env FLAKY_CHECK_RUNS=3 bash "$CHECK" "$WORK/always-pass.sh"

# --- NEG: the command fails on run 2, so the script must fail and name that run.
expect_run UT-FLAKY_neg_fails_on_run_2 1 "ejecución 2" \
  env FLAKY_CHECK_RUNS=5 bash "$CHECK" "$WORK/fails-on-run-2.sh"

# --- NEG: FLAKY_CHECK_RUNS must be a positive integer.
expect_run UT-FLAKY_neg_runs_zero 1 "FLAKY_CHECK_RUNS" \
  env FLAKY_CHECK_RUNS=0 bash "$CHECK" "$WORK/always-pass.sh"
expect_run UT-FLAKY_neg_runs_not_a_number 1 "FLAKY_CHECK_RUNS" \
  env FLAKY_CHECK_RUNS=abc bash "$CHECK" "$WORK/always-pass.sh"

# --- Default: without FLAKY_CHECK_RUNS the script runs 200 times (PLAN §9.2 constant).
expect_run UT-FLAKY_default_200_runs 0 "200/200" \
  env -u FLAKY_CHECK_RUNS bash "$CHECK" "$WORK/always-pass.sh"

echo
echo "total=$total failed=$failed"
[ "$failed" -eq 0 ]
