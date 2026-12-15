#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Runs a command FLAKY_CHECK_RUNS times (200 by default, PLAN §9.2) and exits 0 only when every run passes
# (PLAN T-0.7, REQ-024, UT-FLAKY). A failing run stops the check and names its number. The command's own exit
# code is not changed: this script only repeats it.
#
# Usage: FLAKY_CHECK_RUNS=<n> scripts/flaky-check.sh <command> [args...]

set -u

RUNS="${FLAKY_CHECK_RUNS:-200}"

case "$RUNS" in
  ''|*[!0-9]*)
    echo "flaky-check: FLAKY_CHECK_RUNS debe ser un entero positivo, no '$RUNS'" >&2
    exit 1
    ;;
esac
if [ "$RUNS" -lt 1 ]; then
  echo "flaky-check: FLAKY_CHECK_RUNS debe ser un entero positivo, no '$RUNS'" >&2
  exit 1
fi

if [ "$#" -lt 1 ]; then
  echo "uso: FLAKY_CHECK_RUNS=<n> scripts/flaky-check.sh <comando> [args...]" >&2
  exit 2
fi

run=1
while [ "$run" -le "$RUNS" ]; do
  if ! "$@"; then
    echo "flaky-check: ejecución $run de $RUNS en rojo" >&2
    exit 1
  fi
  run=$((run + 1))
done

echo "flaky-check: $RUNS/$RUNS ejecuciones en verde"
