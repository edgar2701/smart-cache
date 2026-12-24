#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests the release bundle that is uploaded to the Central Portal (PLAN section 7, task 9). It signs with a key that
# it creates in a temporary GNUPGHOME and deletes at the end: it never uses the keys of whoever runs it. It releases
# to a temporary directory: a bundle in build/release stays. Nothing leaves the machine. Needs gpg, unzip and the Gradle wrapper.
#
# Usage: scripts/test/test-release-bundle.sh

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# A short path: gpg-agent puts its socket in it.
WORK="$(mktemp -d /tmp/sc-release.XXXXXX)" || exit 1
export GNUPGHOME="$WORK/gnupg"
mkdir -m 700 "$GNUPGHOME"

# Gradle leaves each signature next to the file it signed, inside the build. Those made with the keys of this script
# are removed; any other one stays.
remove_throwaway_signatures() {
  local ids file id
  ids="$( (gpg --batch --with-colons --list-secret-keys
    [ ! -d "$WORK/other" ] || gpg --homedir "$WORK/other" --batch --with-colons --list-secret-keys) 2>/dev/null \
    | awk -F: '$1 == "sec" { print $5 }')"
  for file in "$REPO"/smart-cache/build/libs/*.asc "$REPO"/smart-cache/build/publications/*/*.asc; do
    [ -f "$file" ] || continue
    id="$(gpg --batch --list-packets "$file" 2>/dev/null | sed -n 's/.*keyid \([0-9A-F]*\).*/\1/p' | head -1)"
    case $'\n'"$ids"$'\n' in *$'\n'"$id"$'\n'*) [ -z "$id" ] || rm -f "$file" ;; esac
  done
}

SENTINEL=""
cleanup() {
  remove_throwaway_signatures
  [ -z "$SENTINEL" ] || rm -f "$SENTINEL"
  gpgconf --kill all >/dev/null 2>&1
  [ ! -d "$WORK/other" ] || gpgconf --homedir "$WORK/other" --kill all >/dev/null 2>&1
  rm -rf "$WORK"
}
trap cleanup EXIT

total=0
failed=0

report() { # name command...
  local name="$1"
  shift
  total=$((total + 1))
  if "$@" >"$WORK/last.log" 2>&1; then
    echo "OK     $name"
  else
    echo "FALLO  $name"
    sed 's/^/       /' "$WORK/last.log" | tail -20
    failed=$((failed + 1))
  fi
}

property() { sed -n "s/^$1=//p" "$REPO/gradle.properties"; }

GROUP="$(property smartcache.group)"
VERSION="$(property smartcache.version)"
URL="$(property smartcache.pom.url)"
BASE="smart-cache-$VERSION"
DIR="$(printf '%s' "$GROUP" | tr . /)/smart-cache/$VERSION"
RELEASE="$WORK/release"
ZIP="$RELEASE/$BASE-bundle.zip"
POM="$WORK/bundle/$DIR/$BASE.pom"

# The signing properties of whoever runs this are always overridden, also with "no key".
gradle_release() { # key-name tasks...
  local key="$1"
  shift
  (cd "$REPO" && ./gradlew "$@" --console=plain "-Psmartcache.releaseDirectory=$RELEASE" \
    "-Psigning.gnupg.homeDir=$GNUPGHOME" "-Psigning.gnupg.keyName=$key" "-Psigning.gnupg.passphrase=")
}

gpg --batch --quiet --pinentry-mode loopback --passphrase '' --quick-gen-key \
  "smart-cache throwaway <throwaway@users.noreply.github.com>" rsa3072 sign,cert 1d >/dev/null 2>&1 || exit 1
FPR="$(gpg --batch --with-colons --list-secret-keys | awk -F: '$1 == "fpr" { print $10; exit }')"

# Stands for a real bundle that is waiting to be uploaded: this script must leave build/release as it is. The file
# is its own.
SENTINEL="$REPO/build/release/repository/sentinel.$$"
mkdir -p "${SENTINEL%/*}" && : >"$SENTINEL" || exit 1

# Without a key there is no bundle, not even an unsigned one.
no_key_no_bundle() {
  ! gradle_release "" releaseBundle && [ ! -e "$ZIP" ]
}
report "bundle_without_key_fails" no_key_no_bundle

# Publishing to the local directory works without a key: the consumer check uses it.
report "local_publication_without_key" gradle_release "" :smart-cache:publishAllPublicationsToReleaseStagingRepository

report "bundle_is_built" gradle_release "$FPR!" releaseBundle
mkdir -p "$WORK/bundle"
unzip -q "$ZIP" -d "$WORK/bundle" 2>/dev/null

exact_layout() {
  local expected="" file suffix
  for file in "$BASE.jar" "$BASE.module" "$BASE.pom" "$BASE-javadoc.jar" "$BASE-sources.jar"; do
    for suffix in "" .asc .md5 .sha1; do
      expected="$expected$DIR/$file$suffix"$'\n'
    done
  done
  diff <(printf '%s' "$expected" | LC_ALL=C sort) <(cd "$WORK/bundle" && find . -type f | sed 's|^\./||' | LC_ALL=C sort)
}
report "bundle_has_exactly_the_expected_files" exact_layout

digest() { # algorithm file
  if command -v "${1}sum" >/dev/null; then "${1}sum" "$2" | cut -d' ' -f1; else
    case "$1" in md5) md5 -q "$2" ;; sha1) shasum -a 1 "$2" | cut -d' ' -f1 ;; esac
  fi
}

checksums_match() {
  local file algorithm count=0
  for file in "$WORK/bundle/$DIR"/*.{jar,pom,module}; do
    for algorithm in md5 sha1; do
      [ "$(digest "$algorithm" "$file")" = "$(cat "$file.$algorithm")" ] || { echo "$file.$algorithm"; return 1; }
      count=$((count + 1))
    done
  done
  [ "$count" -eq 10 ]
}
report "checksums_match" checksums_match

# Every signature verifies, and it is made with the primary key.
signatures_verify() {
  local file status count=0
  for file in "$WORK/bundle/$DIR"/*.{jar,pom,module}; do
    status="$(gpg --batch --status-fd 1 --verify "$file.asc" "$file" 2>/dev/null)" || { echo "$file"; return 1; }
    printf '%s\n' "$status" | grep -qE "^\[GNUPG:\] VALIDSIG $FPR .* $FPR\$" || { echo "$status"; return 1; }
    count=$((count + 1))
  done
  [ "$count" -eq 5 ]
}
report "signatures_verify_with_the_primary_key" signatures_verify

pom_has() { grep -qF -- "$1" "$POM" || { echo "POM lacks: $1"; return 1; }; }
pom_is_complete() {
  local text
  for text in "<groupId>$GROUP</groupId>" "<artifactId>smart-cache</artifactId>" "<version>$VERSION</version>" \
    "<name>smart-cache</name>" "<description>" "<url>$URL</url>" \
    "<name>Apache-2.0</name>" "<email>12528422+edgar2701@users.noreply.github.com</email>" \
    "<connection>scm:git:$URL.git</connection>" \
    "<artifactId>valkey-glide</artifactId>"; do
    pom_has "$text" || return 1
  done
  # protobuf-java is compileOnly: it is not a dependency of the library. No other repositories either.
  ! grep -qE 'protobuf-java|<repositories>' "$POM"
}
report "pom_is_complete" pom_is_complete

# The coordinates that are published (PLAN section 7, task 9), written here on purpose and not read from the build:
# releases on Central are immutable. The code package is another thing and does not have to match the group.
published_coordinates() {
  [ -f "$WORK/bundle/io/github/edgar2701/smart-cache/$VERSION/$BASE.pom" ] \
    && pom_has "<groupId>io.github.edgar2701</groupId>" && pom_has "<artifactId>smart-cache</artifactId>"
}
report "published_coordinates" published_coordinates

jars_have_content() {
  unzip -l "$WORK/bundle/$DIR/$BASE-sources.jar" | grep -q '/SmartCaches\.kt$' \
    && unzip -p "$WORK/bundle/$DIR/$BASE-javadoc.jar" README.txt | grep -q 'sources' \
    && unzip -l "$WORK/bundle/$DIR/$BASE.jar" | grep -q 'META-INF/LICENSE$' \
    && unzip -l "$WORK/bundle/$DIR/$BASE.jar" | grep -q 'META-INF/NOTICE$'
}
report "jars_have_content" jars_have_content

# The module name for the module path. Written here on purpose: once published, applications refer to it.
jar_declares_its_module_name() {
  local manifest
  manifest="$(unzip -p "$WORK/bundle/$DIR/$BASE.jar" META-INF/MANIFEST.MF | tr -d '\r')"
  printf '%s\n' "$manifest" | grep -qx 'Automatic-Module-Name: io.github.edgar2701.smartcache' \
    || { printf '%s\n' "$manifest"; return 1; }
}
report "jar_declares_its_module_name" jar_declares_its_module_name

# A second release with another key, without clean: nothing signed with the first one may be reused.
signs_again_with_another_key() {
  local second file status count=0
  gpg --batch --quiet --pinentry-mode loopback --passphrase '' --quick-gen-key \
    "smart-cache second throwaway <second@users.noreply.github.com>" rsa3072 sign,cert 1d || return 1
  second="$(gpg --batch --with-colons --list-secret-keys second@users.noreply.github.com \
    | awk -F: '$1 == "fpr" { print $10; exit }')"
  gradle_release "$second!" releaseBundle >/dev/null || return 1
  mkdir -p "$WORK/second" && unzip -q "$ZIP" -d "$WORK/second" || return 1
  for file in "$WORK/second/$DIR"/*.{jar,pom,module}; do
    status="$(gpg --batch --status-fd 1 --verify "$file.asc" "$file" 2>/dev/null)" || { echo "$file"; return 1; }
    printf '%s\n' "$status" | grep -qE "^\[GNUPG:\] VALIDSIG $second " \
      || { echo "${file##*/} is not signed with the second key"; return 1; }
    count=$((count + 1))
  done
  [ "$count" -eq 5 ]
}
report "signatures_are_made_again_with_another_key" signs_again_with_another_key

# The same key name can mean another key (a name or an email, another GNUPGHOME). Gradle only sees the name.
signs_again_when_the_name_means_another_key() {
  local name=throwaway@users.noreply.github.com other="$WORK/other" second file status count=0
  mkdir -m 700 "$other" || return 1
  gpg --homedir "$other" --batch --quiet --pinentry-mode loopback --passphrase '' --quick-gen-key \
    "smart-cache other throwaway <$name>" rsa3072 sign,cert 1d || return 1
  second="$(gpg --homedir "$other" --batch --with-colons --list-secret-keys | awk -F: '$1 == "fpr" { print $10; exit }')"
  gradle_release "$name" releaseBundle >/dev/null || return 1
  (export GNUPGHOME="$other" && gradle_release "$name" releaseBundle >/dev/null) || return 1
  mkdir -p "$WORK/renamed" && unzip -q "$ZIP" -d "$WORK/renamed" || return 1
  for file in "$WORK/renamed/$DIR"/*.{jar,pom,module}; do
    status="$(gpg --homedir "$other" --batch --status-fd 1 --verify "$file.asc" "$file" 2>/dev/null)"
    printf '%s\n' "$status" | grep -qE "^\[GNUPG:\] VALIDSIG $second " \
      || { echo "${file##*/} still has the signature of the other key"; return 1; }
    count=$((count + 1))
  done
  [ "$count" -eq 5 ]
}
report "signatures_are_made_again_when_the_name_means_another_key" signs_again_when_the_name_means_another_key

# No task can upload by accident: the only publishing repositories are local directories.
only_local_publishing() {
  local tasks
  tasks="$(gradle_release "" :smart-cache:tasks --all)" || return 1
  local other
  other="$(printf '%s\n' "$tasks" | grep -E '^publish[A-Za-z]*To[A-Z]' | awk '{print $1}' \
    | grep -vE 'To(ReleaseStagingRepository|MavenLocal)$')"
  [ -z "$other" ] || { echo "$other"; return 1; }
}
report "only_local_publishing_tasks" only_local_publishing

report "build_release_is_left_alone" test -e "$SENTINEL"
rm -f "$SENTINEL"

echo "----"
echo "Cases: $total, OK: $((total - failed)), FALLO: $failed"
[ "$failed" -eq 0 ]
