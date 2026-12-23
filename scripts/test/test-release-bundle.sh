#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests the release bundle that is uploaded to the Central Portal (PLAN section 7, task 9). It signs with a key that
# it creates in a temporary GNUPGHOME and deletes at the end: it never uses the keys of whoever runs it. Nothing
# leaves the machine. Needs gpg, unzip and the Gradle wrapper.
#
# Usage: scripts/test/test-release-bundle.sh

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# A short path: gpg-agent puts its socket in it.
WORK="$(mktemp -d /tmp/sc-release.XXXXXX)" || exit 1
export GNUPGHOME="$WORK/gnupg"
mkdir -m 700 "$GNUPGHOME"

cleanup() {
  gpgconf --kill all >/dev/null 2>&1
  # A bundle signed with the throwaway key must not stay where the real one is built.
  rm -rf "$WORK" "$REPO/build/release"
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
ZIP="$REPO/build/release/$BASE-bundle.zip"
POM="$WORK/bundle/$DIR/$BASE.pom"

# The signing properties of whoever runs this are always overridden, also with "no key".
gradle_release() { # key-name tasks...
  local key="$1"
  shift
  (cd "$REPO" && ./gradlew "$@" --console=plain \
    "-Psigning.gnupg.homeDir=$GNUPGHOME" "-Psigning.gnupg.keyName=$key" "-Psigning.gnupg.passphrase=")
}

gpg --batch --quiet --pinentry-mode loopback --passphrase '' --quick-gen-key \
  "smart-cache throwaway <throwaway@users.noreply.github.com>" rsa3072 sign,cert 1d >/dev/null 2>&1 || exit 1
FPR="$(gpg --batch --with-colons --list-secret-keys | awk -F: '$1 == "fpr" { print $10; exit }')"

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

jars_have_content() {
  unzip -l "$WORK/bundle/$DIR/$BASE-sources.jar" | grep -q '/SmartCaches\.kt$' \
    && unzip -p "$WORK/bundle/$DIR/$BASE-javadoc.jar" README.txt | grep -q 'sources' \
    && unzip -l "$WORK/bundle/$DIR/$BASE.jar" | grep -q 'META-INF/LICENSE$' \
    && unzip -l "$WORK/bundle/$DIR/$BASE.jar" | grep -q 'META-INF/NOTICE$'
}
report "jars_have_content" jars_have_content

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

echo "----"
echo "Cases: $total, OK: $((total - failed)), FALLO: $failed"
[ "$failed" -eq 0 ]
