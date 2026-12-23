#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests release/verify-signatures.sh, the check made before the bundle is uploaded and again on what Maven Central
# serves. The keys are throwaway ones in a temporary GNUPGHOME. Needs gpg, zip and unzip.
#
# Usage: scripts/test/test-verify-signatures.sh

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
CHECK="$REPO/release/verify-signatures.sh"
WORK="$(mktemp -d /tmp/sc-verify.XXXXXX)" || exit 1
export GNUPGHOME="$WORK/gnupg"
mkdir -m 700 "$GNUPGHOME"

cleanup() {
  gpgconf --kill all >/dev/null 2>&1
  rm -rf "$WORK"
}
trap cleanup EXIT

total=0
failed=0

report() { # name result
  total=$((total + 1))
  if [ "$2" = OK ]; then
    echo "OK     $1"
  else
    echo "FALLO  $1"
    sed 's/^/       /' "$WORK/last.log" | tail -10
    failed=$((failed + 1))
  fi
}

key() { # name usage -> prints the primary fingerprint
  gpg --batch --quiet --pinentry-mode loopback --passphrase '' --quick-gen-key \
    "$1 <$1@users.noreply.github.com>" rsa3072 "$2" 1d >/dev/null 2>&1 || return 1
  gpg --batch --with-colons --list-secret-keys "$1@users.noreply.github.com" | awk -F: '$1 == "fpr" { print $10; exit }'
}

sign() { # key file
  gpg --batch --yes --pinentry-mode loopback --passphrase '' --local-user "$1" --armor --detach-sign "$2"
}

security_md() { # file fingerprint-line
  printf '# Security Policy\n\n## 5. Verifying releases\n\n```\n%s\n```\n\n## 6. Scope\n' "$2" >"$1"
}

A="$(key a sign,cert)" || exit 1
B="$(key b sign,cert)" || exit 1

# A release signed with A, and a SECURITY.md that publishes A, spaced as gpg prints it.
GOOD="$WORK/good"
DIR="$GOOD/io/example/smart-cache/1.0.0"
mkdir -p "$DIR"
for suffix in .pom .module .jar -sources.jar -javadoc.jar; do
  echo "content of $suffix" >"$DIR/smart-cache-1.0.0$suffix"
  sign "$A!" "$DIR/smart-cache-1.0.0$suffix"
  : >"$DIR/smart-cache-1.0.0$suffix.md5"
done
security_md "$WORK/SECURITY.md" "$(printf '%s' "$A" | sed 's/..../& /g')"

passes() { # name target security-md
  if bash "$CHECK" "$2" "$3" >"$WORK/last.log" 2>&1; then report "$1" OK; else report "$1" FALLO; fi
}

fails_with() { # name target security-md message
  if bash "$CHECK" "$2" "$3" >"$WORK/last.log" 2>&1 || ! grep -qF -- "$4" "$WORK/last.log"; then
    report "$1" FALLO
  else
    report "$1" OK
  fi
}

# A copy of the good release, changed by the command, which runs in the directory of its files.
broken() { # name command message
  cp -R "$GOOD" "$WORK/$1"
  (cd "$WORK/$1/io/example/smart-cache/1.0.0" && eval "$2")
  fails_with "$1" "$WORK/$1" "$WORK/SECURITY.md" "$3"
}

passes "good_release_in_a_directory" "$GOOD" "$WORK/SECURITY.md"
(cd "$GOOD" && zip -qr "$WORK/bundle.zip" .)
passes "good_release_in_a_zip" "$WORK/bundle.zip" "$WORK/SECURITY.md"

broken "one_signature_of_another_key" 'sign "$B!" smart-cache-1.0.0.jar' "not signed with the published key"
# One .asc with two good signatures, the published key and another one, in both orders.
broken "two_signatures_published_key_first" \
  'gpg --batch --yes --local-user "$A!" --local-user "$B!" --armor --detach-sign smart-cache-1.0.0.jar' \
  "exactly one signature"
broken "two_signatures_published_key_last" \
  'gpg --batch --yes --local-user "$B!" --local-user "$A!" --armor --detach-sign smart-cache-1.0.0.jar' \
  "exactly one signature"
broken "changed_file" 'echo more >>smart-cache-1.0.0.jar' "bad signature"
broken "missing_signature" 'rm smart-cache-1.0.0.pom.asc' "no signature"
broken "missing_file" 'rm smart-cache-1.0.0-sources.jar smart-cache-1.0.0-sources.jar.asc' "missing"
broken "extra_unsigned_file" 'echo x >other.jar' "no signature"

security_md "$WORK/pending.md" "<PGP-FINGERPRINT-PENDING>"
fails_with "placeholder_not_replaced" "$GOOD" "$WORK/pending.md" "placeholder"
security_md "$WORK/none.md" "not a fingerprint"
fails_with "no_fingerprint" "$GOOD" "$WORK/none.md" "exactly one fingerprint"
security_md "$WORK/other.md" "$B"
fails_with "another_fingerprint_published" "$GOOD" "$WORK/other.md" "not signed with the published key"
fails_with "no_such_target" "$WORK/nothing.zip" "$WORK/SECURITY.md" "not found"

# Central rejects signatures made with a subkey.
C="$(key c cert)" || exit 1
gpg --batch --quiet --pinentry-mode loopback --passphrase '' --quick-add-key "$C" rsa3072 sign 1d >/dev/null 2>&1
security_md "$WORK/subkey.md" "$C"
cp -R "$GOOD" "$WORK/subkey"
for file in "$WORK/subkey/io/example/smart-cache/1.0.0"/*.{pom,module,jar}; do sign "$C" "$file"; done
fails_with "signature_of_a_subkey" "$WORK/subkey" "$WORK/subkey.md" "not signed with the published key"

echo "----"
echo "Cases: $total, OK: $((total - failed)), FALLO: $failed"
[ "$failed" -eq 0 ]
