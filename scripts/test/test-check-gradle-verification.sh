#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests scripts/check-gradle-verification.sh (AT-OS13, ADR-027).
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
    echo "FAIL  $1"
    failed=$((failed + 1))
  fi
}

# Copies the files of the repository (tracked, and untracked but not ignored) into a fresh fixture directory.
make_fixture() { # name -> prints fixture path
  local dir="$WORK/$1"
  mkdir -p "$dir"
  (cd "$REPO" && git ls-files -z --cached --others --exclude-standard | tar --null -T - -cf -) | (cd "$dir" && tar -xf -)
  printf '%s\n' "$dir"
}

# Runs the check on a fixture where the mutation (a shell command run inside
# the fixture) breaks one checked item. The check must fail. When <pattern> is
# given, the failure output must also contain it, so a fixture cannot pass
# because of an unrelated failure.
expect_fail() { # id mutation [pattern]
  local dir out
  dir="$(make_fixture "$1")"
  (cd "$dir" && eval "$2") || { report "$1" FAIL; return; }
  if out="$(bash "$dir/scripts/check-gradle-verification.sh" "$dir" 2>&1)"; then
    report "$1" FAIL
  elif [ -n "${3:-}" ] && ! printf '%s' "$out" | grep -qF -- "$3"; then
    report "$1" FAIL
  else
    report "$1" OK
  fi
}

# Mutations that need more than a one-line sed (portable between GNU and BSD tools).
add_pgp_to_first_artifact() {
  awk '{ print } /<artifact / && !done { print "<pgp value=\"ABCDEF0123456789\"/>"; done = 1 }' gradle/verification-metadata.xml > t \
    && mv t gradle/verification-metadata.xml
}
shorten_first_sha() {
  awk '/<sha256 value="/ && !done { sub(/value="[0-9a-f]+"/, "value=\"abcd\""); done = 1 } { print }' gradle/verification-metadata.xml > t \
    && mv t gradle/verification-metadata.xml
}

# Mutations of the metadata of release/consumer-check. Each one returns non-zero, so that its case
# reports FAIL, when it does not change the file: such a mutation would prove nothing.
CONSUMER_METADATA="release/consumer-check/gradle/verification-metadata.xml"
consumer_awk() { # awk-program
  awk "$1" "$CONSUMER_METADATA" > t && ! cmp -s "$CONSUMER_METADATA" t && mv t "$CONSUMER_METADATA"
}

# The check must pass on the repository itself.
if bash "$CHECK" "$REPO" >/dev/null 2>&1; then
  report "repo_passes" OK
else
  report "repo_passes" FAIL
fi

# AT-OS13: verify-signatures is switched on.
expect_fail "AT-OS13_neg_signatures_on" \
  "sed 's#<verify-signatures>false</verify-signatures>#<verify-signatures>true</verify-signatures>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml" \
  "verify-signatures is not false"

# AT-OS13: metadata verification is switched off.
expect_fail "AT-OS13_neg_metadata_off" \
  "sed 's#<verify-metadata>true</verify-metadata>#<verify-metadata>false</verify-metadata>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml" \
  "verify-metadata is not true"

# AT-OS13: an ignored-keys entry.
expect_fail "AT-OS13_neg_ignored_keys" \
  "sed 's#<verify-signatures>false</verify-signatures>#&<ignored-keys><ignored-key id=\"ABCDEF0123456789\"/></ignored-keys>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml" \
  "<ignored-keys> is not allowed"

# AT-OS13: a trusted-keys entry (no keys at all).
expect_fail "AT-OS13_neg_trusted_key" \
  "sed 's#<verify-signatures>false</verify-signatures>#&<trusted-keys><trusted-key id=\"ABCDEF0123456789\" group=\"com.example\"/></trusted-keys>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml" \
  "<trusted-keys> is not allowed"

# AT-OS13: a trusted-artifacts entry.
expect_fail "AT-OS13_neg_trusted_artifacts" \
  "sed 's#<verify-signatures>false</verify-signatures>#&<trusted-artifacts><trust group=\"com.example\"/></trusted-artifacts>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml" \
  "<trusted-artifacts> is not allowed"

# AT-OS16: an entry with regex="true".
expect_fail "AT-OS16_neg_regex" \
  "sed 's#<verify-signatures>false</verify-signatures>#&<trusted-artifacts><trust file=\".*\" regex=\"true\"/></trusted-artifacts>#' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml" \
  "regex=\"true\" entries are not allowed"

# AT-OS13: a PGP entry.
expect_fail "AT-OS13_neg_pgp" \
  "add_pgp_to_first_artifact" \
  "<pgp> is not allowed"

# AT-OS13: a keyring file.
expect_fail "AT-OS13_neg_keyring" \
  "printf x > gradle/verification-keyring.keys" \
  "a keyring is not allowed"

# AT-OS13: an artifact without SHA-256: the first sha256 line of the metadata is removed.
expect_fail "AT-OS13_neg_missing_sha" \
  "awk '/<sha256 / && !done { done = 1; next } { print }' gradle/verification-metadata.xml > t && mv t gradle/verification-metadata.xml" \
  "artifact without SHA-256"

# AT-OS13: a SHA-256 value that is too short.
expect_fail "AT-OS13_neg_short_sha" \
  "shorten_first_sha" \
  "artifact without SHA-256"

# AT-OS13: no verification metadata at all.
expect_fail "AT-OS13_neg_no_metadata" "rm -f gradle/verification-metadata.xml" \
  "root build lacks gradle/verification-metadata.xml"

# AT-OS13: build-logic is a build of its own and must carry its own verification metadata.
expect_fail "AT-OS13_neg_buildlogic_no_metadata" \
  "rm -f build-logic/gradle/verification-metadata.xml" \
  "build-logic/ lacks gradle/verification-metadata.xml"

# AT-OS13: build-logic must not use signatures either.
expect_fail "AT-OS13_neg_buildlogic_signatures_on" \
  "sed 's#<verify-signatures>false</verify-signatures>#<verify-signatures>true</verify-signatures>#' build-logic/gradle/verification-metadata.xml > t && mv t build-logic/gradle/verification-metadata.xml" \
  "build-logic/: verify-signatures is not false"

# AT-OS13: release/consumer-check carries its own verification metadata, with the same rules. Its only
# exception is one <trust> entry, for the library under test.

expect_fail "AT-OS13_neg_consumer_no_metadata" \
  "test -f \"\$CONSUMER_METADATA\" && rm \"\$CONSUMER_METADATA\"" \
  "release/consumer-check/ lacks gradle/verification-metadata.xml"

expect_fail "AT-OS13_neg_consumer_signatures_on" \
  "consumer_awk '{ sub(/<verify-signatures>false</, \"<verify-signatures>true<\"); print }'" \
  "release/consumer-check/: verify-signatures is not false"

expect_fail "AT-OS13_neg_consumer_metadata_off" \
  "consumer_awk '{ sub(/<verify-metadata>true</, \"<verify-metadata>false<\"); print }'" \
  "release/consumer-check/: verify-metadata is not true"

expect_fail "AT-OS13_neg_consumer_missing_sha" \
  "consumer_awk '/<sha256 / && !done { done = 1; next } { print }'" \
  "release/consumer-check/: artifact without SHA-256"

ONLY_LIBRARY="release/consumer-check/: only io.github.edgar2701:smart-cache may be trusted"

expect_fail "AT-OS13_neg_consumer_second_trust" \
  "consumer_awk '{ print } /<trust / { print \"<trust group=\\\"com.example\\\"/>\" }'" \
  "$ONLY_LIBRARY"

# Counting the lines with a <trust> is not enough.
expect_fail "AT-OS13_neg_consumer_second_trust_same_line" \
  "consumer_awk '{ sub(/<trust [^>]*\\/>/, \"&<trust group=\\\"com.example\\\"/>\"); print }'" \
  "$ONLY_LIBRARY"

expect_fail "AT-OS13_neg_consumer_trust_without_name" \
  "consumer_awk '/<trust / { sub(/ name=\"smart-cache\"/, \"\") } { print }'" \
  "$ONLY_LIBRARY"

expect_fail "AT-OS13_neg_consumer_trust_other_module" \
  "consumer_awk '/<trust / { sub(/ name=\"smart-cache\"/, \" name=\\\"smart-cache-other\\\"\") } { print }'" \
  "$ONLY_LIBRARY"

expect_fail "AT-OS16_neg_consumer_regex" \
  "consumer_awk '{ sub(/<trust /, \"<trust regex=\\\"true\\\" \"); print }'" \
  "release/consumer-check/: regex=\"true\" entries are not allowed"

# Without the entry, the check of a version that is not published yet fails.
expect_fail "AT-OS13_neg_consumer_no_trust" \
  "consumer_awk '!/<trust / { print }'" \
  "$ONLY_LIBRARY"

# The entry carries only group, name and reason: any other attribute is rejected.
expect_fail "AT-OS13_neg_consumer_trust_extra_attribute" \
  "consumer_awk '{ sub(/<trust /, \"<trust version=\\\"0.1.0\\\" \"); print }'" \
  "$ONLY_LIBRARY"

# AT-OS13: the wrapper does not pin the distribution.
expect_fail "AT-OS13_neg_wrapper_sha" \
  "grep -v '^distributionSha256Sum' gradle/wrapper/gradle-wrapper.properties > t && mv t gradle/wrapper/gradle-wrapper.properties" \
  "the wrapper lacks distributionSha256Sum"

echo "----"
echo "Cases: $total, OK: $((total - failed)), FAIL: $failed"
[ "$failed" -eq 0 ]
