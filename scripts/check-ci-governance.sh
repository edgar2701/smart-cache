#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Comprueba AT-OS17 (ciRunsGovernanceScripts): el job `ci` de ci.yml ejecuta
# los scripts de gobernanza y ningún paso del workflow tolera fallos.
#
# Limitación: es una comprobación textual del archivo, no un parser de YAML.
#
# Usage: scripts/check-ci-governance.sh [ruta/a/ci.yml]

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
  echo "ERROR: no existe $CI" >&2
  exit 1
fi

grep -q '^  ci:' "$CI" || err "falta el job ci"
grep -q 'scripts/check-gradle-verification.sh' "$CI" || err "ci no ejecuta scripts/check-gradle-verification.sh"
grep -q 'scripts/check-oss-docs.sh' "$CI" || err "ci no ejecuta scripts/check-oss-docs.sh"
grep -q 'scripts/test/' "$CI" || err "ci no ejecuta scripts/test/*"
if grep -q 'continue-on-error' "$CI"; then
  err "ci contiene continue-on-error: un fallo no tumbaría el job"
fi

if [ "$fail" -eq 0 ]; then
  echo "CI governance checks: OK"
fi
exit "$fail"
