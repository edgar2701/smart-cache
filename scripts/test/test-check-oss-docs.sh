#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests scripts/check-oss-docs.sh. The script must pass on the repository and
# must fail on each negative fixture. Fixtures are built at run time in a
# temporary directory and are never versioned.
#
# Usage: scripts/test/test-check-oss-docs.sh

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
CHECK="$REPO/scripts/check-oss-docs.sh"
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
# the fixture) removes or breaks one checked item. The check must fail, and its
# output must contain the pattern: the message of that item.
expect_fail() { # id mutation pattern
  local dir out
  if [ -z "${3:-}" ]; then
    echo "$1: no expected message" >&2
    report "$1" FAIL
    return
  fi
  dir="$(make_fixture "$1")"
  (cd "$dir" && eval "$2") || { report "$1" FAIL; return; }
  if out="$(bash "$dir/scripts/check-oss-docs.sh" "$dir" 2>&1)"; then
    report "$1" FAIL
  elif ! printf '%s' "$out" | grep -qF -- "$3"; then
    printf '%s\n' "$out" >&2
    report "$1" FAIL
  else
    report "$1" OK
  fi
}

# The check must pass on the repository itself.
if bash "$CHECK" "$REPO" >/dev/null 2>&1; then
  report "repo_passes" OK
else
  report "repo_passes" FAIL
fi

# AT-OS01: a required file is missing.
expect_fail "AT-OS01_neg" 'rm -f MAINTAINERS.md' \
  "AT-OS01: missing file MAINTAINERS.md"
# AT-OS01: the PR template loses its DoD checkboxes.
expect_fail "AT-OS01_neg_dod" "grep -v '^- \\[ \\]' .github/PULL_REQUEST_TEMPLATE.md > t && mv t .github/PULL_REQUEST_TEMPLATE.md" \
  "AT-OS01: PR template must have 5 checkboxes, found 0"
# AT-OS06: no noreply recommendation.
expect_fail "AT-OS06_neg" "grep -v noreply CONTRIBUTING.md > t && mv t CONTRIBUTING.md" \
  "AT-OS06: CONTRIBUTING.md lacks the noreply email recommendation"
# AT-OS06: no sign-off command at all.
expect_fail "AT-OS06_neg_signoff" "grep -vE 'git commit -s|--amend -s|--signoff' CONTRIBUTING.md > t && mv t CONTRIBUTING.md" \
  "AT-OS06: CONTRIBUTING.md lacks 'git commit -s'"
# AT-OS06: no sign-off repair command.
expect_fail "AT-OS06_neg_repair" "sed -e 's/--amend -s/--amend/g' -e 's/--signoff/--sign/g' CONTRIBUTING.md > t && mv t CONTRIBUTING.md" \
  "AT-OS06: CONTRIBUTING.md lacks the sign-off repair command"
# AT-OS07: no Unreleased section.
expect_fail "AT-OS07_neg" "grep -v '## \\[Unreleased\\]' CHANGELOG.md > t && mv t CHANGELOG.md" \
  "AT-OS07: CHANGELOG.md lacks '## [Unreleased]'"
# AT-OS07: a version header that is not SemVer.
expect_fail "AT-OS07_neg_semver" "printf '\\n## [1.0]\\n' >> CHANGELOG.md" \
  "AT-OS07: version header is not SemVer: [1.0]"
# AT-OS12: the 14-day period is removed (the 7-day period stays).
expect_fail "AT-OS12_neg" "sed -E 's/14 (calendar )?days/X/g' SECURITY.md > t && mv t SECURITY.md" \
  "AT-OS12: SECURITY.md lacks the 14-day initial assessment period"
# AT-OS12: section 3 (deadlines) is removed.
expect_fail "AT-OS12_neg_sections" "grep -v '^## 3\\. ' SECURITY.md > t && mv t SECURITY.md" \
  "AT-OS12: SECURITY.md lacks section 3"

echo "----"
echo "Cases: $total, OK: $((total - failed)), FAIL: $failed"
[ "$failed" -eq 0 ]
