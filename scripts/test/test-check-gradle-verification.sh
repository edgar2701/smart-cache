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

# Cases run in the background, at most JOBS at a time (bash 3.2 has no "wait -n": they run in batches).
# Each one writes its line to a file, and the lines are printed at the end in the order of the cases.
JOBS=4
RESULTS="$WORK/results"
mkdir -p "$RESULTS"

# One copy of the files the check reads (tracked, and untracked but not ignored): each case copies it.
BASE="$WORK/base"
mkdir -p "$BASE"
(cd "$REPO" && git ls-files -z --cached --others --exclude-standard -- \
    scripts .github build-logic release gradle 'gradlew*' '*gradle.properties' '*.gradle' '*.gradle.kts' '*.sh' \
  | tar --null -T - -cf -) | (cd "$BASE" && tar -xf -)

# Runs one case on its own copy of BASE and prints its result line.
run_case() { # expectation(fail|pass) id dir pattern mutation...
  local expectation="$1" id="$2" dir="$3" pattern="$4" mutation out status
  shift 4
  cp -R "$BASE" "$dir"
  for mutation in "$@"; do
    (cd "$dir" && eval "$mutation") || { echo "FAIL  $id (the mutation did not apply)"; return; }
  done
  out="$(bash "$dir/scripts/check-gradle-verification.sh" "$dir" 2>&1)"
  status=$?
  rm -rf "$dir"
  if [ "$expectation" = "pass" ]; then
    if [ "$status" -eq 0 ]; then
      echo "OK     $id"
    else
      echo "FAIL  $id (the check rejected it: $(printf '%s' "$out" | head -n 1))"
    fi
  elif [ "$status" -eq 0 ]; then
    echo "FAIL  $id (the check passed)"
  elif [ -n "$pattern" ] && ! printf '%s' "$out" | grep -qF -- "$pattern"; then
    echo "FAIL  $id (it failed without the message: $pattern)"
  else
    echo "OK     $id"
  fi
}

launch() { # expectation id pattern mutation...
  local expectation="$1" id="$2" pattern="$3"
  shift 3
  total=$((total + 1))
  run_case "$expectation" "$id" "$WORK/case$total" "$pattern" "$@" > "$RESULTS/$total" &
  if [ $((total % JOBS)) -eq 0 ]; then wait; fi
}

# Runs the check on a fixture where the mutation (a shell command run inside
# the fixture) breaks one checked item. The check must fail. When <pattern> is
# given, the failure output must also contain it, so a fixture cannot pass
# because of an unrelated failure.
expect_fail() { # id mutation [pattern]
  launch fail "$1" "${3:-}" "$2"
}

# The changes, one or more, are allowed: the check must stay green.
expect_pass() { # id mutation...
  local id="$1"
  shift
  launch pass "$id" "" "$@"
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
total=$((total + 1))
if bash "$CHECK" "$REPO" >/dev/null 2>&1; then
  echo "OK     repo_passes" > "$RESULTS/$total"
else
  echo "FAIL  repo_passes" > "$RESULTS/$total"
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

# ---- Metadata XML: comments, duplicates, spacing, artifacts, the external project ----

ROOT_METADATA="gradle/verification-metadata.xml"
LOGIC_METADATA="build-logic/gradle/verification-metadata.xml"

# Rewrites <file> with an awk program; fails when it changes nothing.
rewrite() { # file awk-program
  awk "$2" "$1" > t && ! cmp -s "$1" t && mv t "$1"
}

COMMENTS="comments and declarations are not allowed"

expect_fail "AT-OS13_neg_comment_hides_value" \
  "rewrite \$ROOT_METADATA '{ sub(/<verify-metadata>true<\\/verify-metadata>/, \"<!-- & --><verify-metadata>false</verify-metadata>\"); print }'" \
  "root build: $COMMENTS"

expect_fail "AT-OS13_neg_buildlogic_multiline_comment" \
  "rewrite \$LOGIC_METADATA '/<verify-metadata>/ { print \"<!--\"; print; print \"-->\"; print \"<verify-metadata>false</verify-metadata>\"; next } { print }'" \
  "build-logic/: $COMMENTS"

expect_fail "AT-OS13_neg_consumer_comment" \
  "consumer_awk '{ print } /<configuration>/ { print \"<!-- note -->\" }'" \
  "release/consumer-check/: $COMMENTS"

expect_fail "AT-OS13_neg_cdata" \
  "rewrite \$ROOT_METADATA '{ print } /<configuration>/ { print \"<![CDATA[<verify-metadata>true</verify-metadata>]]>\" }'" \
  "root build: $COMMENTS"

expect_fail "AT-OS13_neg_doctype" \
  "rewrite \$ROOT_METADATA '{ print } NR == 1 { print \"<!DOCTYPE verification-metadata>\" }'" \
  "root build: $COMMENTS"

# Each setting appears once: the right value does not excuse a second, opposite one.
expect_fail "AT-OS13_neg_second_verify_metadata" \
  "rewrite \$ROOT_METADATA '{ print } /<verify-metadata>/ { print \"<verify-metadata>false</verify-metadata>\" }'" \
  "root build: verify-metadata is not true"

expect_fail "AT-OS13_neg_consumer_second_verify_metadata_same_line" \
  "consumer_awk '{ sub(/<verify-metadata>true<\\/verify-metadata>/, \"&<verify-metadata>false</verify-metadata>\"); print }'" \
  "release/consumer-check/: verify-metadata is not true"

expect_fail "AT-OS13_neg_second_verify_signatures" \
  "rewrite \$ROOT_METADATA '{ print } /<verify-signatures>/ { print \"<verify-signatures>true</verify-signatures>\" }'" \
  "root build: verify-signatures is not false"

expect_fail "AT-OS13_neg_buildlogic_second_verify_signatures_first" \
  "rewrite \$LOGIC_METADATA '/<verify-signatures>/ { print \"<verify-signatures>true</verify-signatures>\" } { print }'" \
  "build-logic/: verify-signatures is not false"

# A forbidden element followed by a tab or a line break.
for element in trusted-artifacts trusted-keys trusted-key ignored-keys trusting pgp; do
  expect_fail "AT-OS13_neg_${element}_tab" \
    "rewrite \$ROOT_METADATA '{ print } /<verify-signatures>/ { print \"<$element\\tgroup=\\\"com.example\\\">\" }'" \
    "<$element> is not allowed"
done
expect_fail "AT-OS13_neg_trusted_artifacts_line_break" \
  "rewrite \$ROOT_METADATA '{ print } /<verify-signatures>/ { print \"<trusted-artifacts\"; print \">\" }'" \
  "<trusted-artifacts> is not allowed"

# An artifact with only SHA-1, and self-closing artifacts.
expect_fail "AT-OS13_neg_only_sha1" \
  "rewrite \$ROOT_METADATA '/<sha256 / && !done { print \"<sha1 value=\\\"0123456789012345678901234567890123456789\\\"/>\"; done = 1; next } { print }'" \
  "root build: artifact without SHA-256"

expect_fail "AT-OS13_neg_self_closing_artifact_before_another" \
  "rewrite \$ROOT_METADATA '{ print } /<component / && !done { print \"<artifact name=\\\"x\\\"/>\"; done = 1 }'" \
  "root build: artifact without SHA-256"

expect_fail "AT-OS13_neg_self_closing_artifact_last" \
  "rewrite \$LOGIC_METADATA '/<\\/component>/ && !done { print \"<artifact name=\\\"x\\\"/>\"; done = 1 } { print }'" \
  "build-logic/: artifact without SHA-256"

expect_fail "AT-OS13_neg_consumer_trust_other_group" \
  "consumer_awk '/<trust / { sub(/group=\"io.github.edgar2701\"/, \"group=\\\"com.example\\\"\") } { print }'" \
  "$ONLY_LIBRARY"

expect_fail "AT-OS13_neg_consumer_trusted_keys" \
  "consumer_awk '{ print } /<verify-signatures>/ { print \"<trusted-keys>\"; print \"</trusted-keys>\" }'" \
  "release/consumer-check/: <trusted-keys> is not allowed"

# ---- Verification turned off outside the XML ----

# The check scans the scripts of the repository, this test included, so the forms it rejects are never
# written whole here: they are composed from these pieces.
DEP="dependency"
CAP="Dependency"
F="F"
FLAG="--${DEP}-verification"
SHORT="-${F}"
PROP="org.gradle.${DEP}.verification"
SYS="systemProp.$PROP"
DISABLE="disable${CAP}Verification"
MODE_NAME="${DEP}VerificationMode"
NL=$'\n'

STRICT="the dependency verification must stay strict"
WORKFLOW=".github/workflows/ci.yml"

# Appends the lines of $LINE to a file that exists, or creates a file that does not.
append() { # file
  [ -f "$1" ] && printf '%s\n' "$LINE" >> "$1"
}
create() { # file
  [ ! -e "$1" ] && mkdir -p "$(dirname "$1")" && printf '%s\n' "$LINE" > "$1"
}

# Each case adds one form to one file and expects that file to be named.
off_case() { # id append|create file line
  LINE="$4"
  expect_fail "$1" "$2 '$3'" " $3: $STRICT"
}

# 1. The long option.
off_case AT-OS13_neg_flag_space_off append "$WORKFLOW" "        run: ./gradlew build $FLAG off"
off_case AT-OS13_neg_flag_space_lenient append scripts/check-oss-docs.sh "./gradlew build $FLAG lenient"
off_case AT-OS13_neg_flag_equals_off append release/consumer-check/run.sh "./gradlew build $FLAG=off"
off_case AT-OS13_neg_flag_equals_lenient append gradlew "set -- $FLAG=lenient \"\$@\""
off_case AT-OS13_neg_flag_double_quotes create .github/workflows/extra.yaml "      - run: ./gradlew build $FLAG \"off\""
off_case AT-OS13_neg_flag_single_quotes create release/extra.sh "./gradlew build $FLAG 'lenient'"
off_case AT-OS13_neg_flag_equals_quotes append "$WORKFLOW" "        run: ./gradlew build $FLAG=\"off\""
off_case AT-OS13_neg_flag_quoted_argument create .github/actions/extra/action.yml "      run: ./gradlew build '$FLAG=off'"
off_case AT-OS13_neg_flag_continuation append "$WORKFLOW" "          ./gradlew build $FLAG \\${NL}            off"
off_case AT-OS13_neg_flag_continuation_script create scripts/extra.sh "./gradlew build $FLAG \\${NL}  lenient"
off_case AT-OS13_neg_flag_upper_case append "$WORKFLOW" "        run: ./gradlew build $FLAG OFF"
off_case AT-OS13_neg_flag_mixed_case append scripts/check-oss-docs.sh "./gradlew build $FLAG=Lenient"
off_case AT-OS13_neg_flag_variable_value append scripts/check-oss-docs.sh "./gradlew build $FLAG \"\$MODE\""

# The short option.
off_case AT-OS13_neg_short_space_off append "$WORKFLOW" "        run: ./gradlew build $SHORT off"
off_case AT-OS13_neg_short_space_lenient append scripts/check-oss-docs.sh "./gradlew build $SHORT lenient"
off_case AT-OS13_neg_short_attached append release/consumer-check/run.sh "./gradlew ${SHORT}off build"
off_case AT-OS13_neg_short_equals append "$WORKFLOW" "        run: ./gradlew build $SHORT=lenient"
off_case AT-OS13_neg_short_double_quotes create scripts/extra.sh "./gradlew build $SHORT \"off\""
off_case AT-OS13_neg_short_single_quotes append gradlew "set -- $SHORT='lenient' \"\$@\""
off_case AT-OS13_neg_short_upper_case append "$WORKFLOW" "        run: ./gradlew build $SHORT OFF"

# The system property on a command line.
off_case AT-OS13_neg_system_property_off append "$WORKFLOW" "        run: ./gradlew build -D$PROP=off"
off_case AT-OS13_neg_system_property_lenient append scripts/check-oss-docs.sh "./gradlew build -D$PROP=lenient"
off_case AT-OS13_neg_system_property_upper_case create .github/workflows/extra.yml "      - run: ./gradlew build -D$PROP=OFF"

# 2. Every gradle.properties.
off_case AT-OS13_neg_property_equals append gradle.properties "$PROP=off"
off_case AT-OS13_neg_property_equals_lenient create build-logic/gradle.properties "$PROP=lenient"
off_case AT-OS13_neg_property_colon create release/consumer-check/gradle.properties "$PROP:off"
off_case AT-OS13_neg_property_colon_spaces append gradle.properties "$PROP : lenient"
off_case AT-OS13_neg_property_space append gradle.properties "$PROP off"
off_case AT-OS13_neg_property_spaces_around append gradle.properties "  $PROP   =   off  "
off_case AT-OS13_neg_property_upper_case append gradle.properties "$PROP=OFF"
off_case AT-OS13_neg_property_system_prop append gradle.properties "$SYS=off"
off_case AT-OS13_neg_property_system_prop_colon create build-logic/gradle.properties "$SYS: lenient"

# 3. Build scripts.
DISABLING="configurations.all { resolutionStrategy.$DISABLE() }"
off_case AT-OS13_neg_disable_root_kts append build.gradle.kts "$DISABLING"
off_case AT-OS13_neg_disable_module_kts append smart-cache/build.gradle.kts "$DISABLING"
off_case AT-OS13_neg_disable_groovy create release/extra.gradle "$DISABLING"
off_case AT-OS13_neg_disable_buildlogic_kotlin append build-logic/src/main/kotlin/smartcache/buildlogic/HygieneRules.kt \
  "fun Configuration.unchecked() = resolutionStrategy.$DISABLE()"
SETTING="gradle.startParameter.$MODE_NAME = org.gradle.api.artifacts.verification.${CAP}VerificationMode.OFF"
off_case AT-OS13_neg_mode_settings_kts append settings.gradle.kts "$SETTING"
off_case AT-OS13_neg_mode_groovy create extra.gradle "$SETTING"
off_case AT-OS13_neg_mode_precompiled_script append build-logic/src/main/kotlin/smartcache.publishing.gradle.kts "$SETTING"

# The long option also works with a single dash.
ONE_DASH="-${DEP}-verification"
off_case AT-OS13_neg_one_dash_workflow append "$WORKFLOW" "        run: ./gradlew build $ONE_DASH off"
off_case AT-OS13_neg_one_dash_script append scripts/check-oss-docs.sh "./gradlew build $ONE_DASH off"

# Lines of a .properties file: an even number of backslashes does not continue the line, and a lone CR
# ends it.
CR=$'\r'
off_case AT-OS13_neg_property_after_even_backslashes append gradle.properties "a=b\\\\${NL}$PROP=off"
off_case AT-OS13_neg_property_after_comment_and_cr append gradle.properties "# note${CR}$PROP=off"
off_case AT-OS13_neg_property_after_line_and_cr append gradle.properties "a=b${CR}$PROP=off"
off_case AT-OS13_neg_property_space_after_even_backslashes append gradle.properties "a=b\\\\${NL}$PROP off"
off_case AT-OS13_neg_property_space_after_line_and_cr append gradle.properties "a=b${CR}$PROP off"

# The option and its value as separate items of a list.
off_case AT-OS13_neg_workflow_args_list append "$WORKFLOW" "          args: [\"$SHORT\", \"off\"]"
COMMAND_OFF="commandLine(\"./gradlew\", \"$FLAG\", \"off\")"
off_case AT-OS13_neg_command_line_kts append build.gradle.kts "$COMMAND_OFF"
off_case AT-OS13_neg_command_line_buildlogic_kotlin append build-logic/src/main/kotlin/smartcache/buildlogic/HygieneRules.kt "$COMMAND_OFF"

# Directories named like build outputs are still read under .github and scripts.
off_case AT-OS13_neg_action_in_build_dir create .github/actions/build/action.yml "      run: ./gradlew build $FLAG off"
off_case AT-OS13_neg_script_in_out_dir create scripts/out/x.sh "./gradlew build $FLAG off"
off_case AT-OS13_neg_script_in_target_dir create scripts/target/x.sh "./gradlew build $FLAG off"

# A script whose name holds a line break is rejected for its name: its path cannot be printed on one line.
LINE="./gradlew build $FLAG off"
expect_fail AT-OS13_neg_script_name_with_line_break "create 'scripts/a${NL}b.sh'" \
  "a file name holds a line break"

# The long option as the default value of a shell variable.
off_case AT-OS13_neg_flag_default_value_equals append scripts/check-oss-docs.sh "./gradlew build \"\${V:-$FLAG=off}\""
off_case AT-OS13_neg_flag_default_value_space append scripts/check-oss-docs.sh "./gradlew build \${V:-$FLAG off}"

# The short option as the default value of a shell variable, and after two hyphens.
off_case AT-OS13_neg_short_default_value_space append scripts/check-oss-docs.sh "./gradlew build \${V:-$SHORT off}"
off_case AT-OS13_neg_short_default_value_attached append scripts/check-oss-docs.sh "./gradlew build \${V:-${SHORT}off}"
off_case AT-OS13_neg_short_two_dashes append scripts/check-oss-docs.sh "./gradlew build -$SHORT off"

# A call of a build script broken after a comma.
off_case AT-OS13_neg_command_line_short_next_line append build.gradle.kts "commandLine(\"./gradlew\", \"$SHORT\",${NL}    \"off\")"
off_case AT-OS13_neg_command_line_buildlogic_next_line append build-logic/src/main/kotlin/smartcache/buildlogic/HygieneRules.kt \
  "commandLine(\"./gradlew\", \"$FLAG\",${NL}    \"off\")"
off_case AT-OS13_neg_set_property_next_line append build.gradle.kts "System.setProperty(\"$PROP\",${NL}    \"off\")"

# Metadata: an extra checksum to trust, and processing instructions.
ALSO='<also-trust value=\"0000000000000000000000000000000000000000000000000000000000000000\"/>'
ALSO_PROGRAM="/<sha256 / && !done { sub(/\\/>[[:space:]]*\$/, \">$ALSO</sha256>\"); done = 1 } { print }"
expect_fail "AT-OS13_neg_also_trust" \
  "rewrite \$ROOT_METADATA \"\$ALSO_PROGRAM\"" \
  "root build: <also-trust> is not allowed"
expect_fail "AT-OS13_neg_consumer_also_trust" \
  "consumer_awk \"\$ALSO_PROGRAM\"" \
  "release/consumer-check/: <also-trust> is not allowed"

expect_fail "AT-OS13_neg_processing_instruction" \
  "rewrite \$ROOT_METADATA '{ print } NR == 1 { print \"<?xml-stylesheet href=\\\"x\\\"?>\" }'" \
  "root build: $COMMENTS"
expect_fail "AT-OS13_neg_processing_instruction_on_first_line" \
  "rewrite \$LOGIC_METADATA 'NR == 1 { \$0 = \$0 \"<?note?>\" } { print }'" \
  "build-logic/: $COMMENTS"

# What stays allowed next to the forms above.
allowed_case() { # id append|create file line
  LINE="$4"
  expect_pass "$1" "$2 '$3'"
}
allowed_case AT-OS13_pos_flag_strict append "$WORKFLOW" "        run: ./gradlew build $FLAG strict"
allowed_case AT-OS13_pos_flag_equals_strict append scripts/check-oss-docs.sh "./gradlew build $FLAG=strict"
allowed_case AT-OS13_pos_system_property_strict append "$WORKFLOW" "        run: ./gradlew build -D$PROP=strict"
allowed_case AT-OS13_pos_property_strict append gradle.properties "$PROP=strict"
allowed_case AT-OS13_pos_property_system_prop_strict append gradle.properties "$SYS = strict"
allowed_case AT-OS13_pos_grep_fixed_string append scripts/check-oss-docs.sh "grep $SHORT official README.md"
allowed_case AT-OS13_pos_awk_separator append scripts/check-oss-docs.sh "awk $SHORT: '{ print \$1 }' README.md"
allowed_case AT-OS13_pos_property_commented append gradle.properties "#$PROP=off"
allowed_case AT-OS13_pos_enable_verification append build.gradle.kts \
  "configurations.all { resolutionStrategy.enable${CAP}Verification() }"
allowed_case AT-OS13_pos_one_dash_strict append scripts/check-oss-docs.sh "./gradlew build $ONE_DASH strict"
allowed_case AT-OS13_pos_workflow_args_list_strict append "$WORKFLOW" "          args: [\"$SHORT\", \"strict\"]"
COMMAND_STRICT="commandLine(\"./gradlew\", \"$FLAG\", \"strict\")"
allowed_case AT-OS13_pos_command_line_kts_strict append build.gradle.kts "$COMMAND_STRICT"
allowed_case AT-OS13_pos_command_line_buildlogic_strict append build-logic/src/main/kotlin/smartcache/buildlogic/HygieneRules.kt "$COMMAND_STRICT"
allowed_case AT-OS13_pos_flag_default_value_strict append scripts/check-oss-docs.sh "./gradlew build \"\${V:-$FLAG=strict}\""
allowed_case AT-OS13_pos_short_default_value_strict append scripts/check-oss-docs.sh "./gradlew build \${V:-$SHORT strict}"
allowed_case AT-OS13_pos_command_line_next_line_strict append build.gradle.kts "commandLine(\"./gradlew\", \"$FLAG\",${NL}    \"strict\")"
allowed_case AT-OS13_pos_set_property_next_line_strict append build.gradle.kts "System.setProperty(\"$PROP\",${NL}    \"strict\")"

wait
i=1
while [ "$i" -le "$total" ]; do
  line="$(cat "$RESULTS/$i")"
  echo "$line"
  case "$line" in
    OK*) ;;
    *) failed=$((failed + 1)) ;;
  esac
  i=$((i + 1))
done

echo "----"
echo "Cases: $total, OK: $((total - failed)), FAIL: $failed"
[ "$failed" -eq 0 ]
