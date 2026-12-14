#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Replaces every group-wide trust entry of gradle/verification-metadata.xml
# (<trusted-key> or <trusting> with regex="true" or with only a group) by one
# <trusted-key> per component, with group, name and version (AT-OS13, AT-OS16).
#
# Gradle writes the group-wide entries itself when it generates the metadata
# from scratch. This script narrows them. It reads the signer of every
# <artifact>.asc in a Gradle cache (caches/modules-2/files-2.1), maps the
# signing subkey to its primary key through the keyring, and takes the primary
# fingerprint from the <trusted-key> ids already in the metadata. It never
# invents trust: a signer that is not in the keyring, or whose fingerprint is
# not among the trusted keys of the metadata, is an error and the metadata is
# left unchanged. Gradle still verifies the signatures when the build runs.
#
# Artifacts that have their own <sha256> entry are left to that entry. Artifacts
# without an .asc get no entry.
#
# Usage: scripts/expand-gradle-trust.sh <verification-metadata.xml> <keyring.keys> <gradle-cache-dir>

set -u

if [ "$#" -ne 3 ]; then
  echo "usage: $0 <verification-metadata.xml> <keyring.keys> <gradle-cache-dir>" >&2
  exit 2
fi
META="$1"
KEYRING="$2"
CACHE="$3"

for f in "$META" "$KEYRING"; do
  [ -f "$f" ] || { echo "error: $f not found" >&2; exit 2; }
done
[ -d "$CACHE" ] || { echo "error: $CACHE is not a directory" >&2; exit 2; }
command -v gpg >/dev/null 2>&1 || { echo "error: gpg is required" >&2; exit 2; }
grep -q '<trusted-keys>' "$META" || { echo "error: $META has no <trusted-keys> block" >&2; exit 2; }

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Signing key id -> primary key id (a primary key maps to itself).
gpg --list-packets "$KEYRING" 2>/dev/null | awk '
  /^:public key packet:/     { want = "primary"; next }
  /^:public sub key packet:/ { want = "sub"; next }
  /^[ \t]*keyid:/ {
    id = toupper($2)
    if (want == "primary") { primary = id; print id, id }
    else if (want == "sub") { print id, primary }
    want = ""
  }
' > "$TMP/keyring-map"

# Primary key id (last 16 hex digits) -> fingerprint, from the trusted keys of the metadata.
grep -o '<trusted-key id="[^"]*"' "$META" | sed 's/.*id="//; s/"$//' | tr 'a-f' 'A-F' | sort -u \
  | awk '{ print substr($0, length($0) - 15), $0 }' > "$TMP/fingerprints"

# Attributes helper shared by the awk programs below.
ATTR='
  function attr(line, k) {
    if (match(line, "[ ]" k "=\"[^\"]*\"")) return substr(line, RSTART + length(k) + 3, RLENGTH - length(k) - 4)
    return ""
  }'

# Own entries already in the metadata (group, name and version, no regex): "id group name version".
awk "$ATTR"'
  function emit(id, line,   g, n, v) {
    g = attr(line, "group"); n = attr(line, "name"); v = attr(line, "version")
    if (id != "" && g != "" && n != "" && v != "" && line !~ /regex="true"/) print toupper(id), g, n, v
  }
  /<trusted-key / { cur = attr($0, "id"); emit(cur, $0); if ($0 ~ /\/>[ \t]*$/) cur = "" }
  /<trusting /    { emit(cur, $0) }
  /<\/trusted-key>/ { cur = "" }
' "$META" > "$TMP/own-existing"

# Artifacts that have their own SHA-256 entry: "group:name:version:file".
awk "$ATTR"'
  /<component / { g = attr($0, "group"); n = attr($0, "name"); v = attr($0, "version") }
  /<artifact /  { file = attr($0, "name") }
  /<sha256 /    { print g ":" n ":" v ":" file }
' "$META" | sort -u > "$TMP/sha-artifacts"

# Signed artifacts in the cache: <cache>/<group>/<name>/<version>/<hash>/<file>.asc.
errors=0
: > "$TMP/own-new"
while IFS= read -r asc; do
  [ -n "$asc" ] || continue
  rel="${asc#"$CACHE"/}"
  group="${rel%%/*}"; rest="${rel#*/}"
  name="${rest%%/*}"; rest="${rest#*/}"
  version="${rest%%/*}"; rest="${rest#*/}"
  file="${rest#*/}"; file="${file%.asc}"
  coord="$group:$name:$version"

  if grep -qxF "$coord:$file" "$TMP/sha-artifacts"; then
    continue
  fi

  signer="$(gpg --list-packets "$asc" 2>/dev/null | sed -n 's/^:signature packet:.*keyid \([0-9A-Fa-f]*\).*/\1/p' | head -1 | tr 'a-f' 'A-F')"
  if [ -z "$signer" ]; then
    echo "error: $coord: no signature found in $file.asc" >&2
    errors=$((errors + 1)); continue
  fi
  primary="$(awk -v k="$signer" '$1 == k { print $2; exit }' "$TMP/keyring-map")"
  if [ -z "$primary" ]; then
    echo "error: $coord: $file is signed by key $signer, which is not in the keyring" >&2
    errors=$((errors + 1)); continue
  fi
  fpr="$(awk -v k="$primary" '$1 == k { print $2; exit }' "$TMP/fingerprints")"
  if [ -z "$fpr" ]; then
    echo "error: $coord: $file is signed by key $primary, whose fingerprint is not among the trusted keys of the metadata" >&2
    errors=$((errors + 1)); continue
  fi
  echo "$fpr $group $name $version" >> "$TMP/own-new"
done <<EOF
$(find "$CACHE" -type f -name '*.asc' | sort)
EOF

if [ "$errors" -gt 0 ]; then
  echo "expand-gradle-trust: $errors error(s); $META left unchanged" >&2
  exit 1
fi

# New <trusted-keys> body: own entries, sorted and unique.
cat "$TMP/own-existing" "$TMP/own-new" | LC_ALL=C sort -u \
  | awk '{ printf "         <trusted-key id=\"%s\" group=\"%s\" name=\"%s\" version=\"%s\"/>\n", $1, $2, $3, $4 }' \
  > "$TMP/body"

# Rewrite the file: keep everything outside <trusted-keys>, replace its content.
awk -v body="$TMP/body" '
  /<trusted-keys>/ {
    print
    while ((getline line < body) > 0) print line
    skip = 1; next
  }
  /<\/trusted-keys>/ { skip = 0 }
  !skip { print }
' "$META" > "$TMP/metadata.new"

mv "$TMP/metadata.new" "$META"
echo "expand-gradle-trust: $(wc -l < "$TMP/body" | tr -d ' ') own trusted-key entries in $META"
exit 0
