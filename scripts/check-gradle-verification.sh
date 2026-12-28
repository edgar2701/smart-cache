#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Checks the Gradle dependency verification (AT-OS13, ADR-027): SHA-256 checksums only, no signatures,
# no keys and no keyring. Only release/consumer-check may trust one artifact, the library under test.
# Exits 0 when all checks pass, and exits 1 after printing each failed item.
#
# Usage: scripts/check-gradle-verification.sh [repository-root]

set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
failures=0
WRAPPER_PROPERTIES="$ROOT/gradle/wrapper/gradle-wrapper.properties"

fail() {
  echo "FAIL: $1" >&2
  failures=$((failures + 1))
}

# The only <trust> element that <file> may hold: it must be there once, whole on one line, with no
# other attribute than the optional reason.
check_only_library_trusted() { # file label
  local whole='<trust group="io\.github\.edgar2701" name="smart-cache"( reason="[^"]*")?[[:space:]]*/>'
  # Occurrences, not lines. <trusted-artifacts> does not match.
  local all good
  all=$(grep -oE '<trust([[:space:]/>]|$)' "$1" | wc -l)
  good=$(grep -oE "$whole" "$1" | wc -l)
  [ "$all" -eq 1 ] && [ "$good" -eq 1 ] \
    || fail "AT-OS13: $2: only io.github.edgar2701:smart-cache may be trusted"
}

# Applies the AT-OS13 metadata rules to <dir>/gradle/verification-metadata.xml.
# <label> names the directory in messages. A third argument "trusts-library" allows the one trusted
# artifact of check_only_library_trusted.
check_metadata() {
  local dir="$1" label="$2" trust="${3:-}"
  local file="$dir/gradle/verification-metadata.xml"

  if [ ! -f "$file" ]; then
    fail "AT-OS13: $label lacks gradle/verification-metadata.xml"
    return
  fi

  grep -qF '<verify-metadata>true</verify-metadata>' "$file" \
    || fail "AT-OS13: $label: verify-metadata is not true"
  grep -qF '<verify-signatures>false</verify-signatures>' "$file" \
    || fail "AT-OS13: $label: verify-signatures is not false"

  # No keys, no trust shortcuts: every artifact is covered by its own SHA-256 entry.
  local element forbidden="ignored-keys trusted-keys trusted-key trusting pgp"
  if [ "$trust" = "trusts-library" ]; then
    check_only_library_trusted "$file" "$label"
  else
    forbidden="$forbidden trusted-artifacts"
  fi
  for element in $forbidden; do
    if grep -qE "<$element([ />]|$)" "$file"; then
      fail "AT-OS13: $label: <$element> is not allowed"
    fi
  done
  if grep -q 'regex="true"' "$file"; then
    fail "AT-OS16: $label: regex=\"true\" entries are not allowed"
  fi

  # The build has no keyring.
  [ ! -e "$dir/gradle/verification-keyring.keys" ] \
    && [ ! -e "$dir/gradle/verification-keyring.gpg" ] \
    || fail "AT-OS13: $label: a keyring is not allowed"

  # Every component has at least one artifact, and every artifact has a SHA-256 entry of 64 hex digits.
  local components_ok problems
  problems=$(awk '
    /<component / {
      inside = 1; artifacts = 0
      match($0, /group="[^"]*"/); g = substr($0, RSTART + 7, RLENGTH - 8)
      match($0, / name="[^"]*"/); n = substr($0, RSTART + 7, RLENGTH - 8)
      match($0, /version="[^"]*"/); v = substr($0, RSTART + 9, RLENGTH - 10)
      coord = g ":" n ":" v
      next
    }
    inside && /<artifact / { artifacts++; open = 1; has = 0; next }
    inside && open && /<sha256 value="[0-9a-fA-F]+"/ {
      match($0, /value="[0-9a-fA-F]+"/)
      if (RLENGTH - 8 == 64) has = 1
    }
    inside && /<\/artifact>/ { if (!has) print "artifact without SHA-256 in " coord; open = 0 }
    inside && /<\/component>/ { if (artifacts == 0) print "component without artifacts: " coord; inside = 0 }
  ' "$file")
  components_ok=$(grep -c '<component ' "$file")
  [ "$components_ok" -gt 0 ] || fail "AT-OS13: $label: no components in the verification metadata"
  if [ -n "$problems" ]; then
    while IFS= read -r line; do
      fail "AT-OS13: $label: $line"
    done <<EOF2
$problems
EOF2
  fi
}

# AT-OS13: the root build and build-logic (a build of its own) carry their metadata.
check_metadata "$ROOT" "root build"
check_metadata "$ROOT/build-logic" "build-logic/"
# release/consumer-check resolves the library under test, which may not be published yet, so it cannot
# pin its checksum: release/verify-signatures.sh checks the library's signature instead.
check_metadata "$ROOT/release/consumer-check" "release/consumer-check/" trusts-library

# AT-OS13: the wrapper pins the distribution SHA-256.
if [ ! -f "$WRAPPER_PROPERTIES" ]; then
  fail "AT-OS13: gradle/wrapper/gradle-wrapper.properties is missing"
elif ! grep -qE '^distributionSha256Sum=[0-9a-f]{64}$' "$WRAPPER_PROPERTIES"; then
  fail "AT-OS13: the wrapper lacks distributionSha256Sum"
fi

if [ "$failures" -gt 0 ]; then
  echo "Gradle verification checks: $failures failure(s)" >&2
  exit 1
fi
echo "Gradle verification checks: OK"
exit 0
