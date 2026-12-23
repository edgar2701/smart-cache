#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Checks that every file of a release is signed with the primary key whose fingerprint SECURITY.md publishes. Run it on
# the bundle before the upload, and on the files downloaded from Maven Central after it. It stops at the first problem.
#
# Usage: release/verify-signatures.sh <bundle.zip | directory> [SECURITY.md]
#
# gpg must have the public key.

set -eu

fail() {
  echo "FAIL: $1" >&2
  exit 1
}

{ [ "$#" -ge 1 ] && [ "$#" -le 2 ]; } || fail "usage: $0 <bundle.zip | directory> [SECURITY.md]"
TARGET="$1"
SECURITY="${2:-$(cd "$(dirname "$0")/.." && pwd)/SECURITY.md}"
[ -e "$TARGET" ] || fail "not found: $TARGET"
[ -f "$SECURITY" ] || fail "not found: $SECURITY"

! grep -qF 'PGP-FINGERPRINT-PENDING' "$SECURITY" \
  || fail "$SECURITY still has the placeholder: write the fingerprint of the release key in section 5"
# A line of section 5 that is a fingerprint: 40 hexadecimal digits, with or without the spaces gpg prints.
EXPECTED="$(awk '/^## 5\. /{inside = 1; next} /^## /{inside = 0} inside' "$SECURITY" \
  | tr -d ' \t\r' | grep -iE '^[0-9A-F]{40}$' | tr 'a-f' 'A-F' || true)"
[ "$(printf '%s' "$EXPECTED" | grep -c .)" -eq 1 ] \
  || fail "section 5 of $SECURITY must have exactly one fingerprint"

if [ -d "$TARGET" ]; then
  ROOT="$TARGET"
else
  ROOT="$(mktemp -d)"
  trap 'rm -rf "$ROOT"' EXIT
  unzip -q "$TARGET" -d "$ROOT" || fail "cannot unzip $TARGET"
fi

# The five files of the library: none may be absent.
POM="$(find "$ROOT" -type f -name '*.pom')"
[ "$(printf '%s' "$POM" | grep -c .)" -eq 1 ] || fail "missing the POM, or there is more than one"
BASE="${POM%.pom}"
for suffix in .pom .module .jar -sources.jar -javadoc.jar; do
  [ -f "$BASE$suffix" ] || fail "missing ${BASE##*/}$suffix"
done

count=0
while IFS= read -r file; do
  [ -f "$file.asc" ] || fail "no signature for ${file##*/}"
  status="$(gpg --batch --status-fd 1 --verify "$file.asc" "$file" 2>/dev/null)" \
    || fail "bad signature of ${file##*/}, or a key that gpg does not have"
  # A .asc can hold several signatures, and each status line is about one of them: only one is accepted, so that all
  # the lines checked here are about the same one.
  for line in NEWSIG GOODSIG VALIDSIG; do
    [ "$(printf '%s\n' "$status" | grep -c "^\[GNUPG:\] $line\( \|\$\)")" -eq 1 ] \
      || fail "${file##*/}.asc must have exactly one signature, and a good one ($line)"
  done
  ! printf '%s\n' "$status" | grep -qE '^\[GNUPG:\] (EXPSIG|EXPKEYSIG|REVKEYSIG|BADSIG|ERRSIG) ' \
    || fail "bad signature of ${file##*/}: expired, revoked or not verifiable"
  # VALIDSIG gives the key that signed (third field) and its primary key (last one). Both must be the published one.
  printf '%s\n' "$status" \
    | awk -v key="$EXPECTED" '$2 == "VALIDSIG" && $3 == key && $NF == key { found = 1 } END { exit !found }' \
    || fail "${file##*/} is not signed with the published key $EXPECTED"
  count=$((count + 1))
done <<FILES
$(find "$ROOT" -type f ! -name '*.asc' ! -name '*.md5' ! -name '*.sha1' ! -name '*.sha256' ! -name '*.sha512')
FILES

echo "OK: $count files signed with $EXPECTED"
