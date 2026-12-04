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
# Compile all files including Experiment.java (ImmutableExperiment stub is provided)
if javac --release 21 -d "$MINISPRING_OUT" -sourcepath . \
  $(find . -name "*.java") 2>/dev/null; then
  pass "Minispring compiles (all files including ImmutableExperiment stub)"
else
  fail "Minispring compilation failed"
fi

# --- 3. Review file linting ---

log "TEST" "Verifying review files lint correctly"
LINT_SCRIPT="/Users/joao.rodrigues/.claude-optz/skills/code-review/scripts/review_lint.py"

if [ ! -f "$LINT_SCRIPT" ]; then
  fail "review_lint.py not found at $LINT_SCRIPT"
else
  jq -c '.files[]' "$HERE/review-files/manifest.json" | while read -r entry; do
    file=$(echo "$entry" | jq -r '.path')
    expected=$(echo "$entry" | jq -r '.expected')
    args=$(echo "$entry" | jq -r '.lint_args | join(" ")')

    cd "$HERE/review-files"
    if python3 "$LINT_SCRIPT" "$file" $args --json >/dev/null 2>&1; then
      result="pass"
    else
      result="fail"
    fi

    if [ "$result" = "$expected" ]; then
      pass "Review file $file lints as expected ($expected)"
    else
      fail "Review file $file: expected $expected, got $result"
    fi
  done
fi

# --- 4. GH payload fixtures ---

log "TEST" "Verifying GH payload fixtures work with pr_context.sh"
PR_CONTEXT="/Users/joao.rodrigues/.claude-optz/skills/code-review/scripts/pr_context.sh"

if [ ! -f "$PR_CONTEXT" ]; then
  fail "pr_context.sh not found at $PR_CONTEXT"
else
  TEMP_REVIEWS="$WORK_DIR/reviews"
  TEMP_TMP="$WORK_DIR/tmp"
  rm -rf "$TEMP_REVIEWS" "$TEMP_TMP"
  mkdir -p "$TEMP_REVIEWS" "$TEMP_TMP"

  cd "$TEMP_REPO_1"
  export REVIEWS_DIR="$TEMP_REVIEWS"
  export TMPDIR="$TEMP_TMP"

  GOLDEN="$HERE/gh/pr101/golden.md"
  ACTUAL="$WORK_DIR/pr_context_actual.md"

  if "$PR_CONTEXT" 101 --fixture "$HERE/gh/pr101" --markdown > "$ACTUAL" 2>&1; then
    if diff -q "$GOLDEN" "$ACTUAL" >/dev/null 2>&1; then
      pass "pr_context.sh output matches golden file"
    else
      fail "pr_context.sh output differs from golden file"
      diff "$GOLDEN" "$ACTUAL" | head -20 || true
    fi
  else
    fail "pr_context.sh failed with fixture"
    cat "$ACTUAL" | head -10 || true
  fi
fi

# --- 5. Fake-claude scenarios ---

log "TEST" "Verifying fake-claude scenarios"
FAKE_CLAUDE="$HERE/fake-claude/claude"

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

# --- Summary ---

echo ""
if [ "$FAILURES" -eq 0 ]; then
  log "PASS" "All fixture verifications passed"
  exit 0
else
  log "FAIL" "$FAILURES verification(s) failed"
  exit 1
fi
