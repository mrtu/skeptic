#!/bin/bash
set -e

# Run S1 spike on multiple netspring commits to verify it works across time

NETSPRING_ROOT="${NETSPRING_ROOT:-/Users/joao.rodrigues/IdeaProjects/netspring}"
BAZEL_CACHE="${BAZEL_CACHE:-/private/var/tmp/_bazel_$(whoami)/cache/repos/v1/content_addressable/sha256}"
OUTPUT_BASE="${OUTPUT_BASE:-$(pwd)/out/multi-commit}"

echo "=== S1 Multi-Commit Test ==="
echo "Netspring root: $NETSPRING_ROOT"
echo "Bazel cache: $BAZEL_CACHE"
echo "Output base: $OUTPUT_BASE"
echo

# Find commits: current master, one from about 6 months ago, one in between
cd "$NETSPRING_ROOT"

CURRENT_MASTER=$(git rev-parse master)
echo "Current master: $CURRENT_MASTER ($(git log -1 --format='%ci' $CURRENT_MASTER))"

# 6 months ago
SIX_MONTHS_AGO=$(git log master --since="6 months ago" --until="6 months ago" --format='%H' -1)
if [ -z "$SIX_MONTHS_AGO" ]; then
    # Fallback: get a commit from 6 months before master's tip
    MASTER_DATE=$(git log -1 --format='%ci' master)
    SIX_MONTHS_DATE=$(date -v-6m -j -f "%Y-%m-%d %H:%M:%S %z" "$MASTER_DATE" "+%Y-%m-%d" 2>/dev/null || date -d "$MASTER_DATE - 6 months" "+%Y-%m-%d")
    SIX_MONTHS_AGO=$(git log master --before="$SIX_MONTHS_DATE" --format='%H' -1)
fi
echo "Six months ago: $SIX_MONTHS_AGO ($(git log -1 --format='%ci' $SIX_MONTHS_AGO))"

# Middle commit (3 months ago)
THREE_MONTHS_AGO=$(git log master --since="3 months ago" --until="3 months ago" --format='%H' -1)
if [ -z "$THREE_MONTHS_AGO" ]; then
    MASTER_DATE=$(git log -1 --format='%ci' master)
    THREE_MONTHS_DATE=$(date -v-3m -j -f "%Y-%m-%d %H:%M:%S %z" "$MASTER_DATE" "+%Y-%m-%d" 2>/dev/null || date -d "$MASTER_DATE - 3 months" "+%Y-%m-%d")
    THREE_MONTHS_AGO=$(git log master --before="$THREE_MONTHS_DATE" --format='%H' -1)
fi
echo "Three months ago: $THREE_MONTHS_AGO ($(git log -1 --format='%ci' $THREE_MONTHS_AGO))"
echo

# Run spike on each commit
COMMITS=("$CURRENT_MASTER" "$THREE_MONTHS_AGO" "$SIX_MONTHS_AGO")
COMMIT_NAMES=("current-master" "three-months-ago" "six-months-ago")

RESULTS_FILE="$OUTPUT_BASE/results-summary.md"
mkdir -p "$OUTPUT_BASE"
echo "# S1 Multi-Commit Results" > "$RESULTS_FILE"
echo "" >> "$RESULTS_FILE"
echo "Tested on $(date)" >> "$RESULTS_FILE"
echo "" >> "$RESULTS_FILE"

for i in "${!COMMITS[@]}"; do
    COMMIT="${COMMITS[$i]}"
    NAME="${COMMIT_NAMES[$i]}"
    echo "=== Testing commit: $NAME ($COMMIT) ==="

    # Create a temporary worktree for this commit
    WORKTREE="/tmp/netspring-s1-$NAME"
    rm -rf "$WORKTREE"

    cd "$NETSPRING_ROOT"
    git worktree add "$WORKTREE" "$COMMIT" 2>&1 | head -5

    # Run the spike
    OUTPUT_DIR="$OUTPUT_BASE/$NAME"
    mkdir -p "$OUTPUT_DIR"

    SPIKE_DIR="$(cd "$(dirname "$0")" && pwd)"
    cd "$SPIKE_DIR"
    gradle run \
        -Dnetspring.root="$WORKTREE" \
        -Dbazel.cache="$BAZEL_CACHE" \
        -Doutput.dir="$OUTPUT_DIR" \
        2>&1 | tee "$OUTPUT_DIR/run.log"

    # Extract key metrics from log
    echo "## $NAME" >> "$RESULTS_FILE"
    echo "" >> "$RESULTS_FILE"
    echo "Commit: \`$COMMIT\`" >> "$RESULTS_FILE"
    echo "Date: $(cd "$WORKTREE" && git log -1 --format='%ci')" >> "$RESULTS_FILE"
    echo "" >> "$RESULTS_FILE"

    grep "Generated files:" "$OUTPUT_DIR/run.log" >> "$RESULTS_FILE" || echo "Generation: N/A" >> "$RESULTS_FILE"
    grep "Binding completed in" "$OUTPUT_DIR/run.log" >> "$RESULTS_FILE" || echo "Binding: N/A" >> "$RESULTS_FILE"
    grep "Peak heap usage:" "$OUTPUT_DIR/run.log" | tail -1 >> "$RESULTS_FILE" || echo "Memory: N/A" >> "$RESULTS_FILE"
    grep "Netspring resolution, strict" "$OUTPUT_DIR/run.log" >> "$RESULTS_FILE" || echo "Resolution: N/A" >> "$RESULTS_FILE"
    grep "OVERALL:" "$OUTPUT_DIR/run.log" >> "$RESULTS_FILE" || echo "OVERALL: ERROR" >> "$RESULTS_FILE"
    echo "" >> "$RESULTS_FILE"

    # Clean up worktree
    cd "$NETSPRING_ROOT"
    git worktree remove "$WORKTREE" --force

    echo "Results saved to $OUTPUT_DIR"
    echo
done

echo "=== All commits tested ==="
echo "Summary: $RESULTS_FILE"
cat "$RESULTS_FILE"
