#!/usr/bin/env bash
#
# generate-from-manifest.sh - Generate GH payloads and update review files from manifest.json
#
# Usage: generate-from-manifest.sh
#
# Reads fixtures/git/expected-manifest.json and updates:
# - fixtures/gh/pr101/*.json (GitHub API payloads)
# - fixtures/review-files/*.md (head and base SHA lines)
# - fixtures/overlay/**/.ai/meta.json (sourceHash)
#
# This ensures a single source of truth for all SHAs.

set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MANIFEST="$HERE/git/expected-manifest.json"

if [ ! -f "$MANIFEST" ]; then
  echo "Error: $MANIFEST not found" >&2
  exit 1
fi

# Read SHAs from manifest
PR101_HEAD=$(jq -r '.["pr101.head"]' "$MANIFEST")
PR101_BASE=$(jq -r '.["pr101.base"]' "$MANIFEST")
PR101_MERGE_BASE=$(jq -r '.["pr101.merge_base"]' "$MANIFEST")
PR102_HEAD=$(jq -r '.["pr102.head"]' "$MANIFEST")
PR102_BASE=$(jq -r '.["pr102.base"]' "$MANIFEST")

echo "Generating fixtures from manifest:"
echo "  PR 101 head: $PR101_HEAD"
echo "  PR 101 base: $PR101_BASE"
echo "  PR 101 merge-base: $PR101_MERGE_BASE"

# --- Generate GH payloads for PR 101 ---

cat > "$HERE/gh/pr101/pr.json" <<EOF
{
  "number": 101,
  "title": "Add subtract method and User model",
  "url": "https://github.com/example/repo/pull/101",
  "state": "OPEN",
  "mergeable": "MERGEABLE",
  "headRefOid": "$PR101_HEAD",
  "headRefName": "pr101-branch",
  "baseRefName": "master",
  "author": {
    "login": "test-author"
  },
  "additions": 150,
  "deletions": 20,
  "changedFiles": 6,
  "reviews": [
    {
      "author": {"login": "reviewer"},
      "state": "APPROVED"
    }
  ],
  "commits": [
    {"oid": "$PR101_HEAD", "abbreviatedOid": "96c6d84", "committedDate": "2026-01-09T11:00:00Z", "messageHeadline": "Add executable build script", "authors": [{"name": "test-author"}]}
  ],
  "body": ""
}
EOF

cat > "$HERE/gh/pr101/git.json" <<EOF
{
  "merge_base": "$PR101_MERGE_BASE",
  "head_timestamp": "2026-01-09T11:00:00Z"
}
EOF

cat > "$HERE/gh/pr101/prs_stack_up.json" <<EOF
[]
EOF

cat > "$HERE/gh/pr101/prs_stack_down.json" <<EOF
[]
EOF

cat > "$HERE/gh/pr101/threads.json" <<EOF
[]
EOF

cat > "$HERE/gh/pr101/checks.json" <<EOF
{
  "checkSuites": {
    "nodes": [
      {"conclusion": "SUCCESS", "workflowRun": {"workflow": {"name": "CI"}}},
      {"conclusion": "SUCCESS", "workflowRun": {"workflow": {"name": "Tests"}}}
    ]
  }
}
EOF

echo "Generated GH payloads for PR 101"

# --- Update review files with correct SHAs ---

update_review_file() {
  local file="$1"
  local head_sha="$2"
  local base_sha="$3"

  if [ ! -f "$file" ]; then
    echo "Warning: $file not found, skipping" >&2
    return
  fi

  # Update "Reviewed at head" line
  sed -i.bak "s/| Reviewed at head | \`[0-9a-f]\{40\}\` |/| Reviewed at head | \`$head_sha\` |/" "$file"

  # Update "Base SHA" line
  sed -i.bak "s/| Base SHA | \`[0-9a-f]\{40\}\` |/| Base SHA | \`$base_sha\` |/" "$file"

  rm -f "${file}.bak"
}

update_review_file "$HERE/review-files/NO-ISSUE_pr_101_review.md" "$PR101_HEAD" "$PR101_MERGE_BASE"
update_review_file "$HERE/review-files/NO-ISSUE_pr_101_rereview.md" "$PR101_HEAD" "$PR101_MERGE_BASE"
update_review_file "$HERE/review-files/NO-ISSUE_pr_101_rebase.md" "$PR101_HEAD" "$PR101_MERGE_BASE"
update_review_file "$HERE/review-files/NO-ISSUE_pr_102_severity_change.md" "$PR102_HEAD" "$PR101_MERGE_BASE"

echo "Updated review files with SHAs from manifest"

# --- Update overlay meta.json files (one per module, under <module dir>/.ai/) ---

while IFS= read -r -d '' meta; do
  tmp="$meta.tmp"
  jq --arg hash "$PR101_HEAD" '.sourceHash = $hash' "$meta" > "$tmp"
  mv "$tmp" "$meta"
done < <(find "$HERE/overlay" -path '*/.ai/meta.json' -type f -print0)

echo "Updated overlay/**/.ai/meta.json"

# --- Update golden.md ---

cat > "$HERE/gh/pr101/golden.md" <<EOF
# PR #101 Review - Add subtract method and User model

| Review metadata | |
|---|---|
| PR | [#101](https://github.com/example/repo/pull/101) |
| Repo | \`netspringio/netspring\` |
| Author | test-author |
| Reviewed at head | \`$PR101_HEAD\` |
| Head committed | 2026-01-09 11:00:00 +00:00 |
| Base branch | \`master\` |
| Base SHA | \`$PR101_MERGE_BASE\` |
| Stack position | 1 of 1 (not stacked) |
| Review performed | YYYY-MM-DD |
| Skill version | 2026-09-09 |
| GitHub review state | APPROVED (1 review: reviewer APPROVED) |
| CI | 2 success |
| Verdict | _fill in_ |

## Size

+150 / -20 across 6 files. State: OPEN. Mergeable: MERGEABLE.

## Stack

Not stacked: based directly on \`master\`.

## Existing review threads

None.

## Linear issues

None referenced in the title, body, branch name or commit messages.

## Commits

- \`96c6d84\` Add executable build script (test-author)

## Review file

Suggested: \`NO-ISSUE_pr_101_review.md\`

Not present at \`REVIEWS_DIR/NO-ISSUE_pr_101_review.md\` - this is an initial review.
EOF

echo "Updated gh/pr101/golden.md"

echo ""
echo "All fixtures generated successfully from manifest."
echo "Run 'fixtures/verify.sh' to check consistency."
