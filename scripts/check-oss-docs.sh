#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Checks the open-source documents required by AT-OS01, AT-OS06, AT-OS07 and
# AT-OS12 (docs/plan/ACCEPTANCE-TESTS.md). Exits 0 when all checks pass, and
# exits 1 after printing each missing item.
#
# Usage: scripts/check-oss-docs.sh [repository-root]

set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
failures=0

fail() {
  echo "FAIL: $1" >&2
  failures=$((failures + 1))
}

has_fixed() {
  grep -qF -- "$2" "$ROOT/$1" 2>/dev/null
}

has_regex() {
  grep -qE -- "$2" "$ROOT/$1" 2>/dev/null
}

# AT-OS01: required files exist.
REQUIRED_FILES="LICENSE NOTICE README.md CONTRIBUTING.md CODE_OF_CONDUCT.md SECURITY.md MAINTAINERS.md .github/CODEOWNERS CHANGELOG.md .github/PULL_REQUEST_TEMPLATE.md .github/ISSUE_TEMPLATE/bug_report.md .github/ISSUE_TEMPLATE/feature_request.md .github/ISSUE_TEMPLATE/plan_defect.md .github/ISSUE_TEMPLATE/config.yml"
for path in $REQUIRED_FILES; do
  [ -f "$ROOT/$path" ] || fail "AT-OS01: missing file $path"
done

# AT-OS01: the PR template carries the 9-point DoD of PLAN section 0.10 and a DCO line.
PR_TEMPLATE="$ROOT/.github/PULL_REQUEST_TEMPLATE.md"
if [ -f "$PR_TEMPLATE" ]; then
  dod_items=$(grep -c '^- \[ \]' "$PR_TEMPLATE")
  [ "$dod_items" -eq 9 ] || fail "AT-OS01: PR template must have 9 DoD checkboxes, found $dod_items"
  has_fixed ".github/PULL_REQUEST_TEMPLATE.md" "Signed-off-by" || fail "AT-OS01: PR template has no DCO (Signed-off-by) line"
fi

# AT-OS06: CONTRIBUTING explains DCO, sign-off repair and the noreply address.
has_fixed "CONTRIBUTING.md" "git commit -s" || fail "AT-OS06: CONTRIBUTING.md lacks 'git commit -s'"
if ! has_fixed "CONTRIBUTING.md" "git commit --amend -s" \
  && ! has_fixed "CONTRIBUTING.md" "--signoff"; then
  fail "AT-OS06: CONTRIBUTING.md lacks the sign-off repair command ('git commit --amend -s' or '--signoff')"
fi
has_fixed "CONTRIBUTING.md" "noreply" || fail "AT-OS06: CONTRIBUTING.md lacks the noreply email recommendation"

# AT-OS07: CHANGELOG follows Keep a Changelog, has an Unreleased section and SemVer versions.
if [ -f "$ROOT/CHANGELOG.md" ]; then
  has_fixed "CHANGELOG.md" "## [Unreleased]" || fail "AT-OS07: CHANGELOG.md lacks '## [Unreleased]'"
  has_fixed "CHANGELOG.md" "Keep a Changelog" || fail "AT-OS07: CHANGELOG.md does not name 'Keep a Changelog'"
  SEMVER_RE='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-[0-9A-Za-z.-]+)?(\+[0-9A-Za-z.-]+)?$'
  while IFS= read -r header; do
    version=$(printf '%s\n' "$header" | sed -E 's/^## \[([^]]*)\].*/\1/')
    [ "$version" = "Unreleased" ] && continue
    printf '%s\n' "$version" | grep -qE -- "$SEMVER_RE" \
      || fail "AT-OS07: version header is not SemVer: [$version]"
  done <<EOF
$(grep -E '^## \[' "$ROOT/CHANGELOG.md")
EOF
fi

# AT-OS12: SECURITY.md has the 7 required sections of PLAN section 12, in order,
# and the required periods and verification command.
if [ -f "$ROOT/SECURITY.md" ]; then
  for number in 1 2 3 4 5 6 7; do
    has_regex "SECURITY.md" "^## $number\. " || fail "AT-OS12: SECURITY.md lacks section $number"
  done
  has_regex "SECURITY.md" '7 (calendar )?days' || fail "AT-OS12: SECURITY.md lacks the 7-day acknowledgement period"
  has_regex "SECURITY.md" '14 (calendar )?days' || fail "AT-OS12: SECURITY.md lacks the 14-day initial assessment period"
  has_fixed "SECURITY.md" "90 days" || fail "AT-OS12: SECURITY.md lacks the 90-day embargo limit"
  has_fixed "SECURITY.md" "gh attestation verify" || fail "AT-OS12: SECURITY.md lacks 'gh attestation verify'"
fi

if [ "$failures" -gt 0 ]; then
  echo "OSS document checks: $failures failure(s)" >&2
  exit 1
fi
echo "OSS document checks: OK"
exit 0
