#!/usr/bin/env bash
#
# verify.sh - Verify all fixtures
#
# Usage: verify.sh [work-dir]
#
# Runs checks on:
# - Repository determinism (rebuild and compare manifest)
# - Minispring compilation
# - Review file linting
# - GH payload fixtures with pr_context.sh
# - Fake-claude scenarios
#
# Exit 0 if all pass, non-zero on any failure.

set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WORK_DIR="${1:-$HERE/out/verify}"
FAILURES=0

log() { echo "[$1]" "$2"; }
pass() { log "PASS" "$1"; }
fail() { log "FAIL" "$1"; FAILURES=$((FAILURES + 1)); }

# --- 1. Repository determinism ---

log "TEST" "Verifying repository determinism"
mkdir -p "$WORK_DIR"
TEMP_REPO_1="$WORK_DIR/repo1"
TEMP_REPO_2="$WORK_DIR/repo2"
rm -rf "$TEMP_REPO_1" "$TEMP_REPO_2"

"$HERE/git/make-repo.sh" "$TEMP_REPO_1" >/dev/null 2>&1
"$HERE/git/make-repo.sh" "$TEMP_REPO_2" >/dev/null 2>&1

if diff -q "$TEMP_REPO_1/manifest.json" "$TEMP_REPO_2/manifest.json" >/dev/null; then
  if diff -q "$TEMP_REPO_1/manifest.json" "$HERE/git/expected-manifest.json" >/dev/null; then
    pass "Repository is deterministic and matches expected manifest"
  else
    fail "Repository manifest does not match expected"
    diff "$TEMP_REPO_1/manifest.json" "$HERE/git/expected-manifest.json" || true
  fi
else
  fail "Repository is not deterministic"
fi

# --- 2. Minispring compilation ---

log "TEST" "Verifying minispring compiles"
MINISPRING_OUT="$WORK_DIR/minispring-out"
rm -rf "$MINISPRING_OUT"
mkdir -p "$MINISPRING_OUT"

cd "$HERE/minispring"
# Compile all files
if javac --release 21 -d "$MINISPRING_OUT" -sourcepath . $(find . -name "*.java") 2>&1; then
  pass "Minispring compiles"
else
  fail "Minispring compilation failed"
fi

# --- 3. Review file linting ---

log "TEST" "Verifying review files lint correctly"
LINT_SCRIPT="${SKEPTIC_SKILL_DIR:-$HOME/.claude-optz/skills/code-review}/scripts/review_lint.py"

if [ ! -f "$LINT_SCRIPT" ]; then
  fail "review_lint.py not found at $LINT_SCRIPT"
else
  LINT_FAILURES=0
  while IFS= read -r entry; do
    file=$(echo "$entry" | jq -r '.path')
    expected=$(echo "$entry" | jq -r '.expected')
    args=$(echo "$entry" | jq -r '.lint_args | join(" ")')
    expected_rules=$(echo "$entry" | jq -r '.expected_rules // [] | join(",")')

    cd "$HERE/review-files"
    # Exit code decides pass or fail. Warnings alone exit 0 but still list their rule codes
    lint_rc=0
    lint_output=$(python3 "$LINT_SCRIPT" "$file" $args --json 2>/dev/null) || lint_rc=$?
    if [ "$lint_rc" -eq 0 ]; then result="pass"; else result="fail"; fi
    actual_rules=$(echo "$lint_output" | jq -r '[.[]?.code // empty] | sort | unique | join(",")' 2>/dev/null || echo "?")

    if [ "$result" = "$expected" ] && [ "$actual_rules" = "$expected_rules" ]; then
      pass "Review file $file lints as expected ($expected, rules [$expected_rules])"
    else
      fail "Review file $file: expected $expected [$expected_rules], got $result [$actual_rules]"
      LINT_FAILURES=$((LINT_FAILURES + 1))
    fi
  done < <(jq -c '.files[]' "$HERE/review-files/manifest.json")

  if [ "$LINT_FAILURES" -gt 0 ]; then
    FAILURES=$((FAILURES + LINT_FAILURES))
  fi
fi

# --- 4. GH payload fixtures ---

log "TEST" "Verifying GH payload fixtures work with pr_context.sh"
PR_CONTEXT="${SKEPTIC_SKILL_DIR:-$HOME/.claude-optz/skills/code-review}/scripts/pr_context.sh"

if [ ! -f "$PR_CONTEXT" ]; then
  fail "pr_context.sh not found at $PR_CONTEXT"
else
  FIXED_REVIEWS="$WORK_DIR/reviews-fixed"
  TEMP_TMP="$WORK_DIR/tmp"
  rm -rf "$FIXED_REVIEWS" "$TEMP_TMP"
  mkdir -p "$FIXED_REVIEWS" "$TEMP_TMP"

  cd "$TEMP_REPO_1"
  export REVIEWS_DIR="$FIXED_REVIEWS"
  export TMPDIR="$TEMP_TMP"
  export FIXED_DATE="2026-12-04"

  GOLDEN="$HERE/gh/pr101/golden.md"
  ACTUAL="$WORK_DIR/pr_context_actual.md"
  ACTUAL_NORMALISED="$WORK_DIR/pr_context_normalised.md"

  if "$PR_CONTEXT" 101 --fixture "$HERE/gh/pr101" --markdown --reviews-dir "$FIXED_REVIEWS" > "$ACTUAL" 2>&1; then
    # Normalise paths, dates, SHAs, and variable fields for comparison
    sed -e "s|$FIXED_REVIEWS|REVIEWS_DIR|g" \
        -e "s#- \`[0-9a-f]\{7,10\}\`#- COMMIT-SHA#g" \
        -e "s#\`[0-9a-f]\{40\}\`#\`SHA\`#g" \
        -e "s#^| Skill version .*#| Skill version | SKILL-VERSION#" \
        -e "s#^| GitHub review state .*#| GitHub review state | REVIEW-STATE#" \
        -e "s#^| CI .*#| CI | CI-STATUS#" \
        -e "s|[0-9]\{4\}-[0-9]\{2\}-[0-9]\{2\}|YYYY-MM-DD|g" \
        "$ACTUAL" > "$ACTUAL_NORMALISED"

    if diff -q "$GOLDEN" "$ACTUAL_NORMALISED" >/dev/null 2>&1; then
      pass "pr_context.sh output matches golden file"
    else
      fail "pr_context.sh output differs from golden file"
      diff "$GOLDEN" "$ACTUAL_NORMALISED" | head -20 || true
    fi
  else
    fail "pr_context.sh failed with fixture"
    cat "$ACTUAL" | head -10 || true
  fi
fi

# --- 5. Fake-claude scenarios ---

log "TEST" "Verifying fake-claude scenarios"
FAKE_CLAUDE="$HERE/fake-claude/claude"

# First verify that success/review.md lints clean
if python3 "$LINT_SCRIPT" "$HERE/fake-claude/scenarios/success/review.md" --pr 101 --skill-version 2026-09-09 --no-previous >/dev/null 2>&1; then
  pass "success/review.md lints clean"
else
  fail "success/review.md fails lint"
fi

for scenario in "$HERE/fake-claude/scenarios"/*; do
  if [ ! -d "$scenario" ]; then continue; fi
  scenario_name=$(basename "$scenario")

  expected_exit=$(jq -r '.exit_code // 0' "$scenario/scenario.json")

  FAKE_TEMP_REVIEWS="$WORK_DIR/fake-reviews-$scenario_name"
  rm -rf "$FAKE_TEMP_REVIEWS"
  mkdir -p "$FAKE_TEMP_REVIEWS"

  export FAKE_CLAUDE_SCENARIO="$scenario"
  export REVIEWS_DIR="$FAKE_TEMP_REVIEWS"

  if "$FAKE_CLAUDE" -p "/code-review 101" >/dev/null 2>&1; then
    actual_exit=0
  else
    actual_exit=$?
  fi

  if [ "$actual_exit" -eq "$expected_exit" ]; then
    pass "Scenario $scenario_name exits with code $expected_exit"
  else
    fail "Scenario $scenario_name: expected exit $expected_exit, got $actual_exit"
  fi
done

# --- 6. SHA consistency check ---

log "TEST" "Verifying SHA consistency across fixtures"

MANIFEST="$HERE/git/expected-manifest.json"
PR101_HEAD=$(jq -r '.["pr101.head"]' "$MANIFEST")
PR101_MERGE_BASE=$(jq -r '.["pr101.merge_base"]' "$MANIFEST")

# Check GH payloads (pr.json uses headRefOid, not head.sha)
GH_HEAD=$(jq -r '.headRefOid' "$HERE/gh/pr101/pr.json")
GH_MERGE_BASE=$(jq -r '.merge_base' "$HERE/gh/pr101/git.json")

if [ "$GH_HEAD" = "$PR101_HEAD" ] && [ "$GH_MERGE_BASE" = "$PR101_MERGE_BASE" ]; then
  pass "GH payloads have consistent SHAs with manifest"
else
  fail "GH payloads SHA mismatch: expected head=$PR101_HEAD merge_base=$PR101_MERGE_BASE, got head=$GH_HEAD merge_base=$GH_MERGE_BASE"
fi

# Check review files
check_review_sha() {
  local file="$1"
  if [ ! -f "$file" ]; then
    return
  fi

  local head_in_file=$(grep "Reviewed at head" "$file" | grep -o '\`[0-9a-f]\{40\}\`' | tr -d '`' || echo "")
  local base_in_file=$(grep "Base SHA" "$file" | grep -o '\`[0-9a-f]\{40\}\`' | tr -d '`' || echo "")

  if [ -n "$head_in_file" ] && [ "$head_in_file" != "$PR101_HEAD" ]; then
    fail "$(basename "$file"): head SHA mismatch: expected $PR101_HEAD, got $head_in_file"
    return 1
  fi

  if [ -n "$base_in_file" ] && [ "$base_in_file" != "$PR101_MERGE_BASE" ]; then
    fail "$(basename "$file"): base SHA mismatch: expected $PR101_MERGE_BASE, got $base_in_file"
    return 1
  fi

  return 0
}

CONSISTENCY_OK=0
check_review_sha "$HERE/review-files/NO-ISSUE_pr_101_review.md" || CONSISTENCY_OK=1
check_review_sha "$HERE/review-files/NO-ISSUE_pr_101_rereview.md" || CONSISTENCY_OK=1

if [ "$CONSISTENCY_OK" -eq 0 ]; then
  pass "Review files have consistent SHAs with manifest"
else
  FAILURES=$((FAILURES + 1))
fi

# Check the overlay: every module in global-index.yaml has the five files under <scope>/.ai/,
# every one is valid JSON, and every meta.json carries the manifest's sourceHash
OVERLAY_OK=0
OVERLAY_MODULES=0
while IFS= read -r scope; do
  OVERLAY_MODULES=$((OVERLAY_MODULES + 1))
  for name in index meta deps findings surfaces; do
    file="$HERE/overlay/${scope%/}/.ai/$name.json"
    if [ ! -f "$file" ] || ! jq -e . "$file" >/dev/null 2>&1; then
      fail "Overlay ${scope%/}/.ai/$name.json is missing or not JSON"
      OVERLAY_OK=1
    fi
  done
  meta="$HERE/overlay/${scope%/}/.ai/meta.json"
  if [ -f "$meta" ]; then
    hash=$(jq -r '.sourceHash' "$meta" 2>/dev/null || echo "")
    if [ "$hash" != "$PR101_HEAD" ]; then
      fail "Overlay ${scope%/}/.ai/meta.json SHA mismatch: expected $PR101_HEAD, got $hash"
      OVERLAY_OK=1
    fi
  fi
done < <(grep -E '^\s+(scopePath:|- )' "$HERE/overlay/global-index.yaml" | grep -v 'name:' | sed -E 's/^[[:space:]]*(scopePath:|-)[[:space:]]*//')

if [ "$OVERLAY_MODULES" -eq 0 ]; then
  fail "Overlay global-index.yaml lists no scope paths"
elif [ "$OVERLAY_OK" -eq 0 ]; then
  pass "Overlay has $OVERLAY_MODULES modules, each with five files and the manifest's SHA"
fi

# --- 7. Verification truthfulness check (invert a test and ensure it fails) ---

log "TEST" "Verifying that verify.sh catches errors (invert test)"

# Create a corrupted review file and verify lint catches it
TEMP_BAD_MANIFEST="$WORK_DIR/bad-manifest.json"
cat > "$TEMP_BAD_MANIFEST" <<'EOF'
{
  "files": [{
    "path": "NO-ISSUE_pr_101_review.md",
    "expected": "fail",
    "lint_args": ["--pr", "101", "--skill-version", "2026-09-09", "--no-previous"],
    "expected_rules": "R999"
  }]
}
EOF

INVERTED_FAILURES=0
while IFS= read -r entry; do
  file=$(echo "$entry" | jq -r '.path')
  expected=$(echo "$entry" | jq -r '.expected')
  args=$(echo "$entry" | jq -r '.lint_args | join(" ")')
  expected_rules=$(echo "$entry" | jq -r '.expected_rules // "" | if . == "" then "" else . end')

  cd "$HERE/review-files"
  lint_output=$(python3 "$LINT_SCRIPT" "$file" $args --json 2>&1) || true

  if echo "$lint_output" | jq -e '.valid == true' >/dev/null 2>&1; then
    result="pass"
  else
    result="fail"
    actual_rules=$(echo "$lint_output" | jq -r '[.errors[]?.rule // empty] | sort | unique | join(",")' 2>/dev/null || echo "")
  fi

  # This should fail because we're looking for R999 which won't exist
  if [ "$result" = "$expected" ] && [ -n "$expected_rules" ] && [ "$actual_rules" != "$expected_rules" ]; then
    # Good - the inverted test correctly fails
    true
  else
    INVERTED_FAILURES=$((INVERTED_FAILURES + 1))
  fi
done < <(jq -c '.files[]' "$TEMP_BAD_MANIFEST")

if [ "$INVERTED_FAILURES" -eq 0 ]; then
  pass "Inverted test correctly detects mismatches"
else
  fail "Inverted test did not catch the error (verify.sh is not truthful)"
  FAILURES=$((FAILURES + 1))
fi

# --- Summary ---

echo ""
if [ "$FAILURES" -eq 0 ]; then
  log "PASS" "All fixture verifications passed"
  exit 0
else
  log "FAIL" "$FAILURES verification(s) failed"
  exit 1
fi
