#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests scripts/check-gradle-verification.sh (AT-OS13, docs/plan/ACCEPTANCE-TESTS.md).
# The check must pass on the repository and must fail on each negative fixture.
# Fixtures are built at run time in a temporary directory and are never versioned.
#
# Usage: scripts/test/test-check-gradle-verification.sh

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
CHECK="$REPO/scripts/check-gradle-verification.sh"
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

# Copies the repository working tree (without .git) into a fresh fixture directory.
make_fixture() { # name -> prints fixture path
  local dir="$WORK/$1"
  mkdir -p "$dir"
  (cd "$REPO" && tar --exclude=.git -cf - .) | (cd "$dir" && tar -xf -)
  printf '%s\n' "$dir"
}

# Runs the check on a fixture where the mutation (a shell command run inside
# the fixture) breaks one checked item. The check must fail.
expect_fail() { # id mutation
  local dir
  dir="$(make_fixture "$1")"
  (cd "$dir" && eval "$2") || { report "$1" FALLO; return; }
  if bash "$dir/scripts/check-gradle-verification.sh" "$dir" >/dev/null 2>&1; then
    report "$1" FALLO
  else
    report "$1" OK
  fi
}

# The check must pass on the repository itself.
if bash "$CHECK" "$REPO" >/dev/null 2>&1; then
  report "repo_passes" OK
else
  report "repo_passes" FALLO
fi

# AT-OS13: verify-signatures is switched off.
expect_fail "AT-OS13_neg_signatures_off" \
  "sed 's#<verify-signatures>true</verify-signatures>#<verify-signatures>false</verify-signatures>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml"

# AT-OS13: every signer key is replaced by a key that is not in trusted-keys.
expect_fail "AT-OS13_neg_untrusted_key" \
  "sed -E 's#(<trusted-key[^>]*id=\")[^\"]*\"#\\10000000000000000000000000000000000000000\"#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml"

# AT-OS13: a trusted-artifacts entry with a wildcard.
expect_fail "AT-OS13_neg_wildcard" \
  "sed 's#<verify-signatures>true</verify-signatures>#&<trusted-artifacts><trust file=\".*\" regex=\"true\"/></trusted-artifacts>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml"

# AT-OS13: an ignored-keys entry.
expect_fail "AT-OS13_neg_ignored_keys" \
  "sed 's#<verify-signatures>true</verify-signatures>#&<ignored-keys><ignored-key id=\"ABCDEF0123456789\"/></ignored-keys>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml"

# AT-OS13: components without any SHA-256 and not listed in docs/unsigned-dependencies.md.
expect_fail "AT-OS13_neg_missing_sha" \
  "sed '/<sha256 /d' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml"

# AT-OS13: no verification metadata at all.
expect_fail "AT-OS13_neg_no_metadata" "rm -f gradle/verification-metadata.xml"

# AT-OS16: a trusting entry with regex="true" (confianza por grupo entero).
expect_fail "AT-OS16_neg_regex_trusting" \
  "sed 's#<verify-signatures>true</verify-signatures>#&<trusting group=\"^org[.]example\" regex=\"true\"/>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml"

# AT-OS16: a trusted-key with regex="true".
expect_fail "AT-OS16_neg_regex_trusted_key" \
  "sed 's#<trusted-key id=\"\([^\"]*\)\"#<trusted-key id=\"\1\" group=\"^org[.]example\" regex=\"true\"/><trusted-key id=\"\1\"#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml"

echo "----"
echo "Cases: $total, OK: $((total - failed)), FALLO: $failed"
[ "$failed" -eq 0 ]
