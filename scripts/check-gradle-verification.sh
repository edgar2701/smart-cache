#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Checks the Gradle dependency verification (AT-OS13, ADR-027): SHA-256 checksums only, no signatures,
# no keys and no keyring. Only release/consumer-check may trust one artifact, the library under test.
# The metadata files may hold no comment, declaration or processing instruction, except the XML
# declaration that Gradle writes at the start.
#
# It also checks that the repository does not turn the verification off or make it lenient. It scans,
# under the root:
#   - *.sh, gradlew, gradlew.bat, *.gradle, *.gradle.kts, the YAML files under .github and the Kotlin
#     files under build-logic/src, for: the long command line option, with one or two dashes, with any
#     value but strict; its short form with off or lenient; and the system property given any value
#     but strict;
#   - every gradle.properties, for that property with any value but strict;
#   - *.gradle, *.gradle.kts and the Kotlin files under build-logic/src, also for the calls and
#     settings that disable the verification or change its mode.
# Not scanned: Java and Groovy sources, buildSrc sources, YAML outside .github, other kinds of files,
# the version control, IDE and tool directories, and the directories named build outside .github,
# scripts and src. It does not look at the home directory (for example, the gradle.properties of the
# user) nor at the environment, and it does not follow a value built at run time, an escaped property
# name or a short option whose value is on the next line of a YAML block. A call split over lines is
# read whole only when each line ends with a comma (or a backslash).
#
# Exits 0 when all checks pass, and exits 1 after printing each failed item.
#
# Usage: scripts/check-gradle-verification.sh [repository-root]

set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
failures=0
WRAPPER_PROPERTIES="$ROOT/gradle/wrapper/gradle-wrapper.properties"

fail() {
  echo "FAIL: $1" >&2
  failures=$((failures + 1))
}

# The only <trust> element that <file> may hold: it must be there once, whole on one line, with no
# other attribute than the optional reason.
check_only_library_trusted() { # file label
  local whole='<trust group="io\.github\.edgar2701" name="smart-cache"( reason="[^"]*")?[[:space:]]*/>'
  # Occurrences, not lines. <trusted-artifacts> does not match.
  local all good
  all=$(grep -oE '<trust([[:space:]/>]|$)' "$1" | wc -l)
  good=$(grep -oE "$whole" "$1" | wc -l)
  [ "$all" -eq 1 ] && [ "$good" -eq 1 ] \
    || fail "AT-OS13: $2: only io.github.edgar2701:smart-cache may be trusted"
}

# Succeeds when <file> holds the element <name> exactly once, and with <value>. It counts
# occurrences, not lines.
has_only_setting() { # file name value
  local all good
  all=$(grep -oE "<$2([[:space:]/>]|$)" "$1" | wc -l)
  good=$(grep -oF "<$2>$3</$2>" "$1" | wc -l)
  [ "$all" -eq 1 ] && [ "$good" -eq 1 ]
}

# Applies the AT-OS13 metadata rules to <dir>/gradle/verification-metadata.xml.
# <label> names the directory in messages. A third argument "trusts-library" allows the one trusted
# artifact of check_only_library_trusted.
check_metadata() {
  local dir="$1" label="$2" trust="${3:-}"
  local file="$dir/gradle/verification-metadata.xml"

  if [ ! -f "$file" ]; then
    fail "AT-OS13: $label lacks gradle/verification-metadata.xml"
    return
  fi

  # A comment or a CDATA section could hold a right value that Gradle does not read. The files that
  # Gradle writes have none, so they are rejected rather than parsed.
  if sed '1s/^<?xml version="1\.0" encoding="UTF-8"?>//' "$file" | grep -qF -e '<!' -e '<?'; then
    fail "AT-OS13: $label: comments and declarations are not allowed"
  fi
  has_only_setting "$file" verify-metadata true \
    || fail "AT-OS13: $label: verify-metadata is not true"
  has_only_setting "$file" verify-signatures false \
    || fail "AT-OS13: $label: verify-signatures is not false"

  # No keys, no trust shortcuts: every artifact is covered by its own SHA-256 entry.
  local element forbidden="also-trust ignored-keys trusted-keys trusted-key trusting pgp"
  if [ "$trust" = "trusts-library" ]; then
    check_only_library_trusted "$file" "$label"
  else
    forbidden="$forbidden trusted-artifacts"
  fi
  for element in $forbidden; do
    if grep -qE "<$element([[:space:]/>]|$)" "$file"; then
      fail "AT-OS13: $label: <$element> is not allowed"
    fi
  done
  if grep -q 'regex="true"' "$file"; then
    fail "AT-OS16: $label: regex=\"true\" entries are not allowed"
  fi

  # The build has no keyring.
  [ ! -e "$dir/gradle/verification-keyring.keys" ] \
    && [ ! -e "$dir/gradle/verification-keyring.gpg" ] \
    || fail "AT-OS13: $label: a keyring is not allowed"

  # Every component has at least one artifact, and every artifact has a SHA-256 entry of 64 hex digits.
  # One record per tag (RS="<"), so the layout of the lines does not matter.
  local problems
  problems=$(LC_ALL=C awk '
    BEGIN { RS = "<" }
    function attribute(name) {
      if (!match($0, "[ \t\r\n]" name "=\"[^\"]*\"")) return ""
      return substr($0, RSTART + length(name) + 3, RLENGTH - length(name) - 4)
    }
    function end_artifact() {
      if (open && !has) print "artifact without SHA-256 in " coord
      open = 0
    }
    function end_component() {
      end_artifact()
      if (inside && artifacts == 0) print "component without artifacts: " coord
      inside = 0
    }
    /^component[ \t\r\n\/>]/ {
      end_component()
      inside = 1; artifacts = 0; components++
      coord = attribute("group") ":" attribute("name") ":" attribute("version")
      if ($0 ~ /^[^>]*\/>/) end_component()
      next
    }
    inside && /^artifact[ \t\r\n\/>]/ {
      end_artifact()
      artifacts++; open = 1; has = 0
      if ($0 ~ /^[^>]*\/>/) end_artifact()
      next
    }
    open && /^sha256[ \t\r\n]+value="[0-9a-fA-F]+"/ {
      match($0, /value="[0-9a-fA-F]+"/)
      if (RLENGTH - 8 == 64) has = 1
    }
    /^\/artifact>/ { end_artifact() }
    /^\/component>/ { end_component() }
    END {
      end_component()
      if (!components) print "no components in the verification metadata"
    }
  ' "$file")
  if [ -n "$problems" ]; then
    while IFS= read -r line; do
      fail "AT-OS13: $label: $line"
    done <<EOF2
$problems
EOF2
  fi
}

# Prints the path of each file given that turns the dependency verification off or makes it lenient.
# The names it looks for are composed, so that this script, which is scanned too, does not match.
# shellcheck disable=SC2016
STRICT_SCAN='
  BEGIN {
    word = "dependency"; capital = "Dependency"
    option = "((^|[^A-Za-z0-9_-])-|--)" word "-verification"
    property = "org.gradle." word ".verification"
    disabling = "disable" capital "Verification|[Dd]ependency" "VerificationMode"
  }
  function strict(value) { return tolower(value) ~ /^strict([^a-z0-9_-]|$)/ }
  function report() {
    if (!(file in reported)) print file
    reported[file] = 1
  }
  # The long option: whatever follows it, past separators and quotes, must be strict.
  function check_option(rest) {
    while (match(rest, option)) {
      rest = substr(rest, RSTART + RLENGTH)
      if (rest ~ /^[A-Za-z0-9_-]/) continue
      value = rest
      sub(/^[ \t=,"\047\\]+/, "", value)
      if (!strict(value)) report()
    }
  }
  # The system property given a value with "=", as in -Dname=value, or with ",", as in a call.
  function check_property(rest,   at) {
    while ((at = index(rest, property))) {
      rest = substr(rest, at + length(property))
      value = rest
      sub(/^[ \t"\047\\]*/, "", value)
      if (sub(/^[=,][ \t"\047\\]*/, "", value) && !strict(value)) report()
    }
  }
  # A line of a properties file, where the key may also end with ":" or with white space.
  function check_entry(entry) {
    sub(/^[ \t\f]+/, "", entry)
    if (index(entry, "systemProp.") == 1) entry = substr(entry, 12)
    if (index(entry, property) != 1) return
    entry = substr(entry, length(property) + 1)
    if (entry != "" && entry !~ /^[ \t\f=:]/) return
    sub(/^[ \t\f]*[=:]?[ \t\f]*/, "", entry)
    if (tolower(entry) !~ /^strict[ \t\f]*$/) report()
  }
  function check(text) {
    if (text == "") return
    if (kind == "build" && text ~ disabling) report()
    check_property(text)
    if (kind == "properties") {
      check_entry(text)
      return
    }
    check_option(text)
    # The short option. "[F]" keeps this line from matching itself.
    if (text ~ /(^|[^A-Za-z0-9_])-[F][ \t=,"\047\\]*([Oo][Ff][Ff]|[Ll][Ee][Nn][Ii][Ee][Nn][Tt])($|[^A-Za-z0-9_])/)
      report()
  }
  # A continued line is checked as one with the next. In a properties file only an odd number of
  # backslashes continues a line, and a comment does not.
  function continues(text) {
    if (kind == "properties") return match(text, /\\+$/) && RLENGTH % 2 == 1
    return text ~ /\\$/ || (file ~ /\.bat$/ && text ~ /\^$/)
  }
  function read_line(text) {
    if (kind == "properties") {
      if (joined != "") sub(/^[ \t\f]+/, "", text)
      else if (text ~ /^[ \t\f]*[#!]/) return
    }
    if (continues(text)) joined = joined substr(text, 1, length(text) - 1)
    else if (kind == "build" && text ~ /,[ \t]*$/) joined = joined text " "
    else { check(joined text); joined = "" }
  }
  FNR == 1 {
    check(joined); joined = ""
    file = FILENAME; sub(/^\.\//, "", file)
    if (file ~ /(^|\/)gradle\.properties$/) kind = "properties"
    else if (file ~ /\.gradle(\.kts)?$/ || file ~ /^build-logic\/src\/.*\.kts?$/) kind = "build"
    else kind = "command"
  }
  # A lone CR also ends a line of a properties file.
  {
    sub(/\r$/, "")
    if (kind == "properties" && split($0, parts, "\r") > 1)
      for (i = 1; i in parts; i++) read_line(parts[i])
    else read_line($0)
  }
  END { check(joined) }
'

# Finds the files that can change the verification mode, outside version control, tool and build
# output directories, and scans them all with one awk. Finding none of a kind is a failure too.
check_stays_strict() {
  local files bad newline=$'\n'
  if ! files=$(cd "$ROOT" && find . \
    -type d \( -name .git -o -name .gradle -o -name .kotlin -o -name .idea -o -name .claude \
      -o -name .codegraph \
      -o \( -name build ! -path './.github/*' ! -path './scripts/*' ! -path '*/src/*' \) \) -prune \
    -o -name "*$newline*" -exec echo line-break \; \
    -o ! -type d \( -name '*.sh' -o -name gradlew -o -name gradlew.bat -o -name gradle.properties \
      -o -name '*.gradle' -o -name '*.gradle.kts' -o -path './.github/*.yml' -o -path './.github/*.yaml' \
      -o -path './build-logic/src/*.kt' -o -path './build-logic/src/*.kts' \) -print); then
    fail "AT-OS13: the files of the repository could not be listed"
  fi

  # The list has one path per line, so such a name cannot be scanned.
  if grep -qx line-break <<<"$files"; then
    fail "AT-OS13: a file name holds a line break"
    return
  fi

  grep -qE '^\./\.github/workflows/[^/]+\.ya?ml$' <<<"$files" || fail "AT-OS13: no workflow found to scan"
  grep -qE '/gradle\.properties$' <<<"$files" || fail "AT-OS13: no gradle.properties found to scan"
  grep -qE '\.gradle(\.kts)?$' <<<"$files" || fail "AT-OS13: no build script found to scan"
  [ -n "$files" ] || return

  if ! bad=$(cd "$ROOT" && printf '%s\n' "$files" | tr '\n' '\0' | LC_ALL=C xargs -0 awk "$STRICT_SCAN"); then
    fail "AT-OS13: the files of the repository could not be scanned"
  fi
  if [ -n "$bad" ]; then
    while IFS= read -r line; do
      fail "$line: the dependency verification must stay strict"
    done <<EOF3
$bad
EOF3
  fi
}

# AT-OS13: the root build and build-logic (a build of its own) carry their metadata.
check_metadata "$ROOT" "root build"
check_metadata "$ROOT/build-logic" "build-logic/"
# release/consumer-check resolves the library under test, which may not be published yet, so it cannot
# pin its checksum: release/verify-signatures.sh checks the library's signature instead.
check_metadata "$ROOT/release/consumer-check" "release/consumer-check/" trusts-library

# AT-OS13: nothing outside the metadata turns the verification off.
check_stays_strict

# AT-OS13: the wrapper pins the distribution SHA-256.
if [ ! -f "$WRAPPER_PROPERTIES" ]; then
  fail "AT-OS13: gradle/wrapper/gradle-wrapper.properties is missing"
elif ! grep -qE '^distributionSha256Sum=[0-9a-f]{64}$' "$WRAPPER_PROPERTIES"; then
  fail "AT-OS13: the wrapper lacks distributionSha256Sum"
fi

if [ "$failures" -gt 0 ]; then
  echo "Gradle verification checks: $failures failure(s)" >&2
  exit 1
fi
echo "Gradle verification checks: OK"
exit 0
