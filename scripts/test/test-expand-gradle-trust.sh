#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests scripts/expand-gradle-trust.sh (AT-OS13 and AT-OS16, T-0.6).
# The script replaces every group-wide trust entry (regex or plain group) of
# gradle/verification-metadata.xml with one <trusted-key> per component, reading
# the signer from the .asc files in a Gradle cache.
# Keys and signatures are generated at run time in a temporary GNUPGHOME and are
# never versioned.
#
# Usage: scripts/test/test-expand-gradle-trust.sh

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
SCRIPT="$REPO/scripts/expand-gradle-trust.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

export GNUPGHOME="$WORK/gnupg"
mkdir -m 700 "$GNUPGHOME"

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

gen_key() { # name usage -> prints the primary fingerprint
  gpg --batch --pinentry-mode loopback --passphrase '' --quick-generate-key "$1" ed25519 "$2" never >/dev/null 2>&1
  gpg --with-colons --list-keys "$1" 2>/dev/null | awk -F: '$1 == "fpr" { print $10; exit }'
}

# Key A: certify-only primary with a signing subkey (the signer is the subkey).
FPR_A="$(gen_key keyA cert)"
gpg --batch --pinentry-mode loopback --passphrase '' --quick-add-key "$FPR_A" ed25519 sign never >/dev/null 2>&1
SUB_A="$(gpg --with-colons --list-keys "$FPR_A" 2>/dev/null | awk -F: '$1 == "sub" { s = 1 } s && $1 == "fpr" { print $10; exit }')"
# Key B: primary key that signs directly.
FPR_B="$(gen_key keyB sign)"
# Key C: generated but kept out of the keyring.
FPR_C="$(gen_key keyC sign)"
# Key D: primary key without subkeys, exported without user ids (as in the repository keyring),
# so the keyring holds no signature that shows its full fingerprint.
FPR_D="$(gen_key keyD sign)"

KEYRING="$WORK/keyring.keys"
gpg --armor --export "$FPR_A" "$FPR_B" > "$KEYRING"
gpg --armor --export-filter 'keep-uid=uid=none' --export "$FPR_D" >> "$KEYRING"

# sign <signer fingerprint> <cache dir> <group> <name> <version>
sign() {
  local dir="$2/$3/$4/$5/h1"
  mkdir -p "$dir"
  printf 'content of %s\n' "$4" > "$dir/$4-$5.jar"
  gpg --batch --pinentry-mode loopback --passphrase '' --armor --detach-sign \
    --local-user "$1!" --output "$dir/$4-$5.jar.asc" "$dir/$4-$5.jar" >/dev/null 2>&1
}

new_case() { # name -> prints case dir with cache/
  local d="$WORK/$1"
  mkdir -p "$d/cache"
  printf '%s\n' "$d"
}

# write_metadata <file> <trusted-keys body> [components body]
write_metadata() {
  cat > "$1" <<XML
<?xml version="1.0" encoding="UTF-8"?>
<verification-metadata xmlns="https://schema.gradle.org/dependency-verification">
   <configuration>
      <verify-metadata>true</verify-metadata>
      <verify-signatures>true</verify-signatures>
      <trusted-keys>
$2
      </trusted-keys>
   </configuration>
   <components>
${3:-}
   </components>
</verification-metadata>
XML
}

run() { bash "$SCRIPT" "$1/metadata.xml" "$KEYRING" "$1/cache" >"$1/out.txt" 2>&1; }

# 1. A regex group entry becomes one own entry per component. The signer is a subkey and the
#    entry carries the fingerprint of the signing key itself (the one Gradle compares), not the primary.
c="$(new_case regex_expands)"
sign "$SUB_A" "$c/cache" org.a lib 1.0
sign "$SUB_A" "$c/cache" org.a.sub other 2.0
write_metadata "$c/metadata.xml" "         <trusted-key id=\"$FPR_A\" group=\"^org[.]a(\$|([.].*))\" regex=\"true\"/>"
if run "$c" \
  && grep -qF "<trusted-key id=\"$SUB_A\" group=\"org.a\" name=\"lib\" version=\"1.0\"/>" "$c/metadata.xml" \
  && grep -qF "<trusted-key id=\"$SUB_A\" group=\"org.a.sub\" name=\"other\" version=\"2.0\"/>" "$c/metadata.xml" \
  && ! grep -q 'regex="true"' "$c/metadata.xml"; then
  report "regex_expands_per_component" OK
else
  report "regex_expands_per_component" FALLO
fi

# 2. A group-only entry (no name, no version) is also replaced.
c="$(new_case group_only_expands)"
sign "$FPR_B" "$c/cache" org.b lib 1.0
write_metadata "$c/metadata.xml" "         <trusted-key id=\"$FPR_B\" group=\"org.b\"/>"
if run "$c" \
  && grep -qF "<trusted-key id=\"$FPR_B\" group=\"org.b\" name=\"lib\" version=\"1.0\"/>" "$c/metadata.xml" \
  && ! grep -qF "<trusted-key id=\"$FPR_B\" group=\"org.b\"/>" "$c/metadata.xml"; then
  report "group_only_expands_per_component" OK
else
  report "group_only_expands_per_component" FALLO
fi

# 3. A signer that is not in the keyring: the script fails and leaves the metadata untouched.
c="$(new_case signer_not_in_keyring)"
sign "$FPR_C" "$c/cache" org.c lib 1.0
write_metadata "$c/metadata.xml" "         <trusted-key id=\"$FPR_C\" group=\"org.c\"/>"
cp "$c/metadata.xml" "$c/before.xml"
if ! run "$c" && cmp -s "$c/before.xml" "$c/metadata.xml" && grep -q 'org.c:lib:1.0' "$c/out.txt"; then
  report "signer_not_in_keyring_fails" OK
else
  report "signer_not_in_keyring_fails" FALLO
fi

# 4. The fingerprint comes from the keyring, not from the metadata: a signer that is in the
#    keyring but has no <trusted-key> yet gets its own entry with its full fingerprint.
c="$(new_case fingerprint_from_keyring)"
sign "$SUB_A" "$c/cache" org.b lib 1.0
write_metadata "$c/metadata.xml" "         <trusted-key id=\"$FPR_B\" group=\"org.b\"/>"
if run "$c" \
  && grep -qF "<trusted-key id=\"$SUB_A\" group=\"org.b\" name=\"lib\" version=\"1.0\"/>" "$c/metadata.xml"; then
  report "fingerprint_from_keyring" OK
else
  report "fingerprint_from_keyring" FALLO
fi

# 5. A component that already has SHA-256 in the metadata is not given a trusted-key.
c="$(new_case sha256_component_kept)"
sign "$FPR_B" "$c/cache" org.b withsha 1.0
sign "$FPR_B" "$c/cache" org.b nosha 1.0
write_metadata "$c/metadata.xml" "         <trusted-key id=\"$FPR_B\" group=\"org.b\"/>" \
  '      <component group="org.b" name="withsha" version="1.0">
         <artifact name="withsha-1.0.jar">
            <sha256 value="00" origin="test"/>
         </artifact>
      </component>'
if run "$c" \
  && grep -qF 'name="nosha" version="1.0"/>' "$c/metadata.xml" \
  && ! grep -qF 'name="withsha" version="1.0"/>' "$c/metadata.xml" \
  && grep -qF '<sha256 value="00"' "$c/metadata.xml"; then
  report "sha256_component_kept" OK
else
  report "sha256_component_kept" FALLO
fi

# 6. An unsigned artifact in the cache produces no entry and no failure.
c="$(new_case unsigned_ignored)"
mkdir -p "$c/cache/org.b/unsigned/1.0/h1"
printf 'x\n' > "$c/cache/org.b/unsigned/1.0/h1/unsigned-1.0.jar"
write_metadata "$c/metadata.xml" "         <trusted-key id=\"$FPR_B\" group=\"org.b\"/>"
if run "$c" && ! grep -qF 'name="unsigned"' "$c/metadata.xml"; then
  report "unsigned_ignored" OK
else
  report "unsigned_ignored" FALLO
fi

# 7. A second run gives the same file.
c="$(new_case idempotent)"
sign "$SUB_A" "$c/cache" org.a lib 1.0
write_metadata "$c/metadata.xml" "         <trusted-key id=\"$FPR_A\" group=\"^org[.]a(\$|([.].*))\" regex=\"true\"/>"
run "$c"; cp "$c/metadata.xml" "$c/first.xml"
if run "$c" && cmp -s "$c/first.xml" "$c/metadata.xml"; then
  report "idempotent" OK
else
  report "idempotent" FALLO
fi

# 8. A trusting entry nested in a trusted-key with a regex is expanded too.
c="$(new_case trusting_expands)"
sign "$FPR_B" "$c/cache" org.b lib 1.0
write_metadata "$c/metadata.xml" "         <trusted-key id=\"$FPR_B\">
            <trusting group=\"^org[.]b(\$|([.].*))\" regex=\"true\"/>
         </trusted-key>"
if run "$c" \
  && grep -qF "<trusted-key id=\"$FPR_B\" group=\"org.b\" name=\"lib\" version=\"1.0\"/>" "$c/metadata.xml" \
  && ! grep -q '<trusting' "$c/metadata.xml"; then
  report "trusting_expands_per_component" OK
else
  report "trusting_expands_per_component" FALLO
fi

# 9. A primary key without user ids in the keyring: its fingerprint comes from the issuer
#    fingerprint of the .asc, and only if it matches the key id found in the keyring.
c="$(new_case fingerprint_from_signature)"
sign "$FPR_D" "$c/cache" org.d lib 1.0
write_metadata "$c/metadata.xml" "         <trusted-key id=\"$FPR_B\" group=\"org.d\"/>"
if run "$c" \
  && grep -qF "<trusted-key id=\"$FPR_D\" group=\"org.d\" name=\"lib\" version=\"1.0\"/>" "$c/metadata.xml"; then
  report "fingerprint_from_signature_for_uidless_key" OK
else
  report "fingerprint_from_signature_for_uidless_key" FALLO
fi

echo "----"
echo "Cases: $total, OK: $((total - failed)), FALLO: $failed"
[ "$failed" -eq 0 ]
