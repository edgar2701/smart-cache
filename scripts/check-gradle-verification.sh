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

  # Key ids (16 hex digits, primary keys and subkeys) present in the keyring.
  local keyring="$dir/gradle/verification-keyring.keys" keyring_ids=""
  if [ ! -f "$keyring" ]; then
    fail "AT-OS13: $label lacks gradle/verification-keyring.keys"
  elif ! command -v gpg >/dev/null 2>&1; then
    fail "AT-OS13: gpg is required to read gradle/verification-keyring.keys"
  else
    keyring_ids=$(gpg --list-packets "$keyring" 2>/dev/null \
      | sed -n 's/^[[:space:]]*keyid:[[:space:]]*\([0-9A-Fa-f]*\)$/\1/p' | tr 'a-f' 'A-F')
    [ -n "$keyring_ids" ] || fail "AT-OS13: $label: no keys could be read from gradle/verification-keyring.keys"
  fi

  # Every trusted-key must be in the keyring (its last 16 hex digits are a key id there).
  local pgp_values trusted_ids v t ok
  trusted_ids=$(grep -o '<trusted-key id="[^"]*"' "$file" | sed 's/.*id="//; s/"$//' | tr 'a-f' 'A-F')
  for t in $trusted_ids; do
    printf '%s\n' "$keyring_ids" | grep -qxF "$(printf %s "$t" | tail -c 16)" \
      || fail "AT-OS13: $label: trusted key $t is not in gradle/verification-keyring.keys"
  done

  # Every PGP signer key recorded in the metadata must be one of the trusted keys.
  # The match is exact: equal, or one id is the suffix of the other (long id against fingerprint).
  pgp_values=$(grep -o '<pgp value="[^"]*"' "$file" | sed 's/.*value="//; s/"$//' | tr 'a-f' 'A-F')
  for v in $pgp_values; do
    ok=0
    for t in $trusted_ids; do
      case "$t" in *"$v") ok=1; break ;; esac
      case "$v" in *"$t") ok=1; break ;; esac
    done
    [ "$ok" -eq 1 ] || fail "AT-OS13: $label: signer key $v is not in trusted-keys"
  done

  # Own trust entries (group, name and version, no regex): "<key id> <group:name:version>".
  local own_entries
  own_entries=$(awk '
    function attr(line, k) {
      if (match(line, "[ ]" k "=\"[^\"]*\"")) return substr(line, RSTART + length(k) + 3, RLENGTH - length(k) - 4)
      return ""
    }
    function emit(id, line,   g, n, v) {
      g = attr(line, "group"); n = attr(line, "name"); v = attr(line, "version")
      if (id != "" && g != "" && n != "" && v != "" && line !~ /regex="true"/) print toupper(id), g ":" n ":" v
    }
    /<trusted-key / { cur = attr($0, "id"); emit(cur, $0); if ($0 ~ /\/>[ \t]*$/) cur = "" }
    /<trusting / { emit(cur, $0) }
    /<\/trusted-key>/ { cur = "" }
  ' "$file")

  # Every component is covered by a SHA-256 entry, or by its own trusted-key whose key is in the
  # keyring, or is listed with its reason in docs/unsigned-dependencies.md (AT-OS13, amended 2026-12-13).
  local components coord status covered kid
  components=$(awk '
    /<component / {
      inside = 1; has = 0; unsigned = 0
      match($0, /group="[^"]*"/); g = substr($0, RSTART + 7, RLENGTH - 8)
      match($0, / name="[^"]*"/); n = substr($0, RSTART + 7, RLENGTH - 8)
      match($0, /version="[^"]*"/); v = substr($0, RSTART + 9, RLENGTH - 10)
      coord = g ":" n ":" v
    }
    inside && /<sha256 / { has = 1; if ($0 ~ /reason="Artifact is not signed"/) unsigned = 1 }
    inside && /<\/component>/ {
      print (has ? "SHA" : "NOSHA") "\t" (unsigned ? "UNSIGNED" : "-") "\t" coord; inside = 0
    }
  ' "$file")
  if [ -z "$components" ]; then
    fail "AT-OS13: $label: no components in the verification metadata"
  fi
  while IFS=$'\t' read -r status unsigned coord; do
    [ -n "$status" ] || continue
    # AT-OS13 (amended, T-0.6): a SHA-256 entry that records "Artifact is not signed" is accepted by
    # hash only, so the artifact must be listed as unsigned in docs/unsigned-dependencies.md.
    if [ "$unsigned" = "UNSIGNED" ] && { [ ! -f "$UNSIGNED_DOC" ] || ! grep -qF "\`$coord\`" "$UNSIGNED_DOC"; }; then
      fail "AT-OS13: $label: $coord has an unsigned SHA-256 entry and is not in docs/unsigned-dependencies.md"
    fi
    if [ "$status" = "NOSHA" ]; then
      covered=0
      for kid in $(printf '%s\n' "$own_entries" | awk -v c="$coord" '$2 == c { print $1 }'); do
        if printf '%s\n' "$keyring_ids" | grep -qxF "$(printf %s "$kid" | tail -c 16)"; then covered=1; break; fi
      done
      if [ "$covered" -eq 0 ] && { [ ! -f "$UNSIGNED_DOC" ] || ! grep -qF "\`$coord\`" "$UNSIGNED_DOC"; }; then
        fail "AT-OS13: $label: $coord has no SHA-256 and no own trusted-key in the keyring, and is not in docs/unsigned-dependencies.md"
      fi
    fi
  done <<EOF
$components
EOF
}

# AT-OS13: the root build has the strict metadata.
check_metadata "$ROOT" "root build"

# AT-OS13 (amended 2026-12-14, T-0.6): build-logic is a build of its own and carries its own metadata.
check_metadata "$ROOT/build-logic" "build-logic/"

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
