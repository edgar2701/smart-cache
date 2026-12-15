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
# the fixture) breaks one checked item. The check must fail. When <pattern> is
# given, the failure output must also contain it, so a fixture cannot pass
# because of an unrelated failure.
expect_fail() { # id mutation [pattern]
  local dir out
  dir="$(make_fixture "$1")"
  (cd "$dir" && eval "$2") || { report "$1" FALLO; return; }
  if out="$(bash "$dir/scripts/check-gradle-verification.sh" "$dir" 2>&1)"; then
    report "$1" FALLO
  elif [ -n "${3:-}" ] && ! printf '%s' "$out" | grep -qF -- "$3"; then
    report "$1" FALLO
  else
    report "$1" OK
  fi
}

# Same as expect_fail, but the check must not report an AT-OS13 failure after the
# mutation. Failures of other items (AT-OS16 regex entries) are tolerated, so this
# case tests AT-OS13 on its own.
expect_pass() { # id mutation
  local dir out
  dir="$(make_fixture "$1")"
  (cd "$dir" && eval "$2") || { report "$1" FALLO; return; }
  out="$(bash "$dir/scripts/check-gradle-verification.sh" "$dir" 2>&1)"
  if printf '%s\n' "$out" | grep -E '^FAIL: ' | grep -vF 'AT-OS16' | grep -q .; then
    report "$1" FALLO
  else
    report "$1" OK
  fi
}

# Shell snippet run inside a fixture: adds the component com.example:own:1 without
# SHA-256, plus a trusted-key for it. $KEY_ID is the key id the entry uses.
ADD_OWN_KEY_COMPONENT='
  sed "s#</components>#<component group=\"com.example\" name=\"own\" version=\"1\"><artifact name=\"own-1.jar\"><pgp value=\"$KEY_ID\"/></artifact></component></components>#" gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml
  sed "s#<trusted-keys>#&<trusted-key id=\"$KEY_ID\" group=\"com.example\" name=\"own\" version=\"1\"/>#" gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml'
REAL_KEY_ID='KEY_ID=$(grep -o "<trusted-key id=\"[^\"]*\"" gradle/verification-metadata.xml | head -1 | sed "s/.*id=\"//; s/\"\$//")'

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

# AT-OS13 (amended 2026-12-13): a listed component with neither SHA-256 nor its own
# trusted-key, and not listed in docs/unsigned-dependencies.md. The mutation removes the
# SHA-256 entries of com.google:google:5 and changes the version of its own trusted-key, so
# the signer stays trusted but the component is no longer covered. Components that are
# signed but not listed in <components> are not visible to this check; the strict Gradle
# run in CI is the check for them.
expect_fail "AT-OS13_neg_missing_sha" \
  "awk '/<component group=\"com.google\" name=\"google\" version=\"5\">/{f=1} f && /<sha256 /{next} f && /<\/component>/{f=0} {print}' gradle/verification-metadata.xml | sed '/name=\"google\" version=\"5\"\/>/s/version=\"5\"/version=\"0\"/' > t && mv t gradle/verification-metadata.xml" \
  "com.google:google:5"

# AT-OS13: no verification metadata at all.
expect_fail "AT-OS13_neg_no_metadata" "rm -f gradle/verification-metadata.xml"

# AT-OS16: a trusting entry with regex="true" (confianza por grupo entero).
expect_fail "AT-OS16_neg_regex_trusting" \
  "sed 's#<verify-signatures>true</verify-signatures>#&<trusting group=\"^org[.]example\" regex=\"true\"/>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml"

# AT-OS16: a trusted-key with regex="true".
expect_fail "AT-OS16_neg_regex_trusted_key" \
  "sed 's#<trusted-key id=\"\([^\"]*\)\"#<trusted-key id=\"\1\" group=\"^org[.]example\" regex=\"true\"/><trusted-key id=\"\1\"#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml"

# AT-OS13 (amended 2026-12-13): a component without SHA-256 is covered by its own
# trusted-key (group, name, version) whose key is in the keyring.
expect_pass "AT-OS13_pos_component_with_own_key" "$REAL_KEY_ID; $ADD_OWN_KEY_COMPONENT"

# AT-OS13: the same component, but its trusted-key is not in gradle/verification-keyring.keys.
expect_fail "AT-OS13_neg_own_key_not_in_keyring" \
  "KEY_ID=0000000000000000000000000000000000000001; $ADD_OWN_KEY_COMPONENT" \
  "com.example:own:1"

# AT-OS13: a signer key that only matches a trusted key by a substring in the middle of its id.
expect_fail "AT-OS13_neg_signer_substring" \
  "$REAL_KEY_ID; sed \"s#</components>#<component group=\\\"com.example\\\" name=\\\"sub\\\" version=\\\"1\\\"><artifact name=\\\"sub-1.jar\\\"><pgp value=\\\"\$(printf %s \"\$KEY_ID\" | cut -c5-20)\\\"/><sha256 value=\\\"00\\\"/></artifact></component></components>#\" gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml" \
  "is not in trusted-keys"

# AT-OS13 (amended, T-0.6): a component with an unsigned SHA-256 entry (reason "Artifact is not
# signed") must be listed in docs/unsigned-dependencies.md, even though its SHA-256 covers it. The
# mutation drops aopalliance from that list.
expect_fail "AT-OS13_neg_unsigned_sha_not_documented" \
  "grep -v 'aopalliance:aopalliance:1.0' docs/unsigned-dependencies.md > t && mv t docs/unsigned-dependencies.md" \
  "aopalliance:aopalliance:1.0 has an unsigned SHA-256 entry"

# AT-OS13 (amended, T-0.6): build-logic is a build of its own and must carry its own
# verification metadata. Without it the check reports the missing file.
expect_fail "AT-OS13_neg_buildlogic_no_metadata" \
  "rm -f build-logic/gradle/verification-metadata.xml" \
  "build-logic/ lacks gradle/verification-metadata.xml"

echo "----"
echo "Cases: $total, OK: $((total - failed)), FALLO: $failed"
[ "$failed" -eq 0 ]
