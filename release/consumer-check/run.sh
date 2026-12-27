#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Uses the published library from a project outside the build, in Kotlin and in Java and in the three modes, against a
# real Valkey in Docker. It runs twice: reading the Gradle module metadata, and reading only the POM, as Maven does.
#
# Usage:
#   release/consumer-check/run.sh <version> <repository> [<kotlin-version>]
#     <repository>      "central" (Maven Central) or the directory of a local Maven repository.
#     <kotlin-version>  compiler of the Kotlin application; by default, the one of the build of the library.
#
# Before publication:
#   ./gradlew :smart-cache:publishAllPublicationsToReleaseStagingRepository
#   release/consumer-check/run.sh 0.1.0 build/release/repository
# After publication:
#   release/consumer-check/run.sh 0.1.0 central
#
# It uses an empty Gradle home, so nothing comes from a cache: everything is downloaded again.
#
# Every download is verified against gradle/verification-metadata.xml (SHA-256 only, ADR-027), except the library under
# test. When a version changes (Gradle, a plugin, a dependency, or the Kotlin that ci.yml passes), regenerate it from
# the root of the repository, then cross-check the new checksums with Maven Central as ADR-027 says:
#   ./gradlew :smart-cache:publishAllPublicationsToReleaseStagingRepository
#   file=release/consumer-check/gradle/verification-metadata.xml
#   awk '/<\/components>/{skip=0} !skip{print} /<components>/{skip=1}' "$file" >"$file.new" && mv "$file.new" "$file"
#   home="$(mktemp -d)"
#   for kotlin in "" 2.2.0; do
#     for pom_only in false true; do
#       GRADLE_USER_HOME="$home" ./gradlew --project-dir release/consumer-check --no-daemon --no-build-cache \
#         --refresh-dependencies --write-verification-metadata sha256 \
#         "-Pconsumer.version=$(sed -n 's/^smartcache.version=//p' gradle.properties)" \
#         "-Pconsumer.repository=$PWD/build/release/repository" "-Pconsumer.pomOnly=$pom_only" \
#         ${kotlin:+"-Pconsumer.kotlin=$kotlin"} clean :kotlin-app:installDist :java-app:installDist
#     done
#   done
#   rm -rf "$home"
# Then review `git diff`: a changed checksum for an artifact whose version did not change means stop.

set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
[ "$#" -eq 2 ] || [ "$#" -eq 3 ] || { echo "Usage: $0 <version> <central|repository-directory> [<kotlin-version>]" >&2; exit 2; }
VERSION="$1"
REPOSITORY="$2"
KOTLIN="${3:-}"
if [ "$REPOSITORY" != central ]; then
  REPOSITORY="$(cd "$REPOSITORY" && pwd)"
fi

# The same Valkey image as the tests of the library.
IMAGE="$(sed -n 's/.*const val IMAGE = "\(.*\)"/\1/p' \
  "$ROOT"/smart-cache/src/valkeyTest/kotlin/io/github/edgar2701/smartcache/*/Docker.kt)"
[ -n "$IMAGE" ] || { echo "Valkey image not found in Docker.kt" >&2; exit 1; }

GRADLE_HOME="$(mktemp -d)"
CONTAINER=""
cleanup() {
  [ -z "$CONTAINER" ] || docker rm --force --volumes "$CONTAINER" >/dev/null
  rm -rf "$GRADLE_HOME"
}
trap cleanup EXIT

CONTAINER="$(docker run --detach --label smartcache.consumer-check --publish 127.0.0.1::6379 "$IMAGE")"
VALKEY_PORT="$(docker port "$CONTAINER" 6379/tcp | head -1 | sed 's/.*://')"
export VALKEY_PORT
ready=""
for _ in $(seq 1 100); do
  if [ "$(docker exec "$CONTAINER" valkey-cli ping 2>/dev/null)" = PONG ]; then ready=yes; break; fi
  sleep 0.2
done
[ -n "$ready" ] || { echo "Valkey did not start" >&2; exit 1; }

for pom_only in false true; do
  echo "== smart-cache $VERSION from $REPOSITORY, only the POM: $pom_only, Kotlin: ${KOTLIN:-of the build}"
  GRADLE_USER_HOME="$GRADLE_HOME" "$ROOT/gradlew" --project-dir "$HERE" --no-daemon --console=plain \
    --no-build-cache --refresh-dependencies \
    "-Pconsumer.version=$VERSION" "-Pconsumer.repository=$REPOSITORY" "-Pconsumer.pomOnly=$pom_only" \
    ${KOTLIN:+"-Pconsumer.kotlin=$KOTLIN"} \
    clean :kotlin-app:run :java-app:run
done
echo "Consumer check: OK"
