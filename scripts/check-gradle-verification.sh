#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Checks the Gradle dependency verification required by AT-OS13
# (docs/plan/ACCEPTANCE-TESTS.md). Exits 0 when all checks pass, and exits 1
# after printing each failed item.
#
# Usage: scripts/check-gradle-verification.sh [repository-root]

set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
failures=0
UNSIGNED_DOC="$ROOT/docs/unsigned-dependencies.md"
WRAPPER_PROPERTIES="$ROOT/gradle/wrapper/gradle-wrapper.properties"

fail() {
  echo "FAIL: $1" >&2
  failures=$((failures + 1))
}

# Applies the AT-OS13 metadata rules to <dir>/gradle/verification-metadata.xml.
# <label> names the directory in messages.
check_metadata() {
  local dir="$1" label="$2"
  local file="$dir/gradle/verification-metadata.xml"

  if [ ! -f "$file" ]; then
    fail "AT-OS13: $label lacks gradle/verification-metadata.xml"
    return
  fi

  grep -qF '<verify-metadata>true</verify-metadata>' "$file" \
    || fail "AT-OS13: $label: verify-metadata is not true"
  grep -qF '<verify-signatures>true</verify-signatures>' "$file" \
    || fail "AT-OS13: $label: verify-signatures is not true"
  if grep -q '<ignored-keys' "$file"; then
    fail "AT-OS13: $label: <ignored-keys> is not allowed"
  fi

  # <trusted-artifacts> must not use wildcards (a '*' or regex="true" inside the element).
  if ! awk '
    /<trusted-artifacts/ { inside = 1 }
    inside && (/\*/ || /regex="true"/) { bad = 1 }
    /<\/trusted-artifacts>/ { inside = 0 }
    END { exit (bad ? 1 : 0) }
  ' "$file"; then
    fail "AT-OS13: $label: <trusted-artifacts> uses wildcards"
  fi

  # AT-OS16: no trust entry may use regex="true" (trusted-key or trusting), anywhere in the file.
  if grep -q 'regex="true"' "$file"; then
    fail "AT-OS16: $label: regex=\"true\" trust entries are not allowed"
  fi

  # Every PGP signer key recorded in the metadata must be listed in trusted-keys.
  local pgp_values trusted_ids v t ok
  pgp_values=$(grep -o '<pgp value="[^"]*"' "$file" | sed 's/.*value="//; s/"$//' | tr 'a-f' 'A-F')
  trusted_ids=$(grep -o '<trusted-key id="[^"]*"' "$file" | sed 's/.*id="//; s/"$//' | tr 'a-f' 'A-F')
  for v in $pgp_values; do
    ok=0
    for t in $trusted_ids; do
      case "$t" in *"$v"*) ok=1; break ;; esac
      case "$v" in *"$t"*) ok=1; break ;; esac
    done
    [ "$ok" -eq 1 ] || fail "AT-OS13: $label: signer key $v is not in trusted-keys"
  done

  # Every component needs SHA-256 entries, or must be listed with its reason in docs/unsigned-dependencies.md.
  local components coord status
  components=$(awk '
    /<component / {
      inside = 1; has = 0
      match($0, /group="[^"]*"/); g = substr($0, RSTART + 7, RLENGTH - 8)
      match($0, / name="[^"]*"/); n = substr($0, RSTART + 7, RLENGTH - 8)
      match($0, /version="[^"]*"/); v = substr($0, RSTART + 9, RLENGTH - 10)
      coord = g ":" n ":" v
    }
    inside && /<sha256 / { has = 1 }
    inside && /<\/component>/ { print (has ? "SHA" : "NOSHA") "\t" coord; inside = 0 }
  ' "$file")
  if [ -z "$components" ]; then
    fail "AT-OS13: $label: no components in the verification metadata"
  fi
  while IFS=$'\t' read -r status coord; do
    [ -n "$status" ] || continue
    if [ "$status" = "NOSHA" ]; then
      if [ ! -f "$UNSIGNED_DOC" ] || ! grep -qF "\`$coord\`" "$UNSIGNED_DOC"; then
        fail "AT-OS13: $label: $coord has no SHA-256 and is not in docs/unsigned-dependencies.md"
      fi
    fi
  done <<EOF
$components
EOF
}

# AT-OS13: the root build has the strict metadata.
check_metadata "$ROOT" "root build"

# AT-OS13: the wrapper pins the distribution SHA-256.
if [ ! -f "$WRAPPER_PROPERTIES" ]; then
  fail "AT-OS13: gradle/wrapper/gradle-wrapper.properties is missing"
elif ! grep -qE '^distributionSha256Sum=[0-9a-f]{64}$' "$WRAPPER_PROPERTIES"; then
  fail "AT-OS13: the wrapper lacks distributionSha256Sum"
fi

# AT-OS13: the list of unsigned dependencies exists.
[ -f "$UNSIGNED_DOC" ] || fail "AT-OS13: docs/unsigned-dependencies.md is missing"

# AT-OS13: spikes/ and examples/ carry their own metadata, only when they exist.
for extra in spikes examples; do
  if [ -d "$ROOT/$extra" ]; then
    check_metadata "$ROOT/$extra" "$extra/"
  fi
done

if [ "$failures" -gt 0 ]; then
  echo "Gradle verification checks: $failures failure(s)" >&2
  exit 1
fi
echo "Gradle verification checks: OK"
exit 0
