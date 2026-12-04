#!/bin/bash
set -e

# Simple script to run S1 on 3 netspring commits
# Usage: ./run-three-commits.sh

NETSPRING_ROOT="${NETSPRING_ROOT:-/Users/joao.rodrigues/IdeaProjects/netspring}"
BAZEL_CACHE="${BAZEL_CACHE:-/private/var/tmp/_bazel_joao.rodrigues/cache/repos/v1/content_addressable/sha256}"
SPIKE_DIR="$(cd "$(dirname "$0")" && pwd)"
OUTPUT_BASE="$SPIKE_DIR/out/multi-commit"

echo "=== S1 Three-Commit Test ==="
echo "Netspring root: $NETSPRING_ROOT"
echo "Bazel cache: $BAZEL_CACHE"
echo "Spike dir: $SPIKE_DIR"
echo "Output base: $OUTPUT_BASE"
echo

# Find commits
cd "$NETSPRING_ROOT"
CURRENT_MASTER=$(git rev-parse master)
THREE_MONTHS_AGO=$(git log master --before="3 months ago" --oneline -1 | cut -d' ' -f1)
SIX_MONTHS_AGO=$(git log master --before="6 months ago" --oneline -1 | cut -d' ' -f1)

echo "Commits:"
echo "  Current master: $CURRENT_MASTER"
echo "  Three months ago: $THREE_MONTHS_AGO"
echo "  Six months ago: $SIX_MONTHS_AGO"
echo

# Run on each commit
for COMMIT_NAME in "current" "three-months" "six-months"; do
    case "$COMMIT_NAME" in
        "current") COMMIT=$CURRENT_MASTER ;;
        "three-months") COMMIT=$THREE_MONTHS_AGO ;;
        "six-months") COMMIT=$SIX_MONTHS_AGO ;;
    esac

    echo "=== Testing $COMMIT_NAME ($COMMIT) ==="

    # Create worktree
    WORKTREE="/tmp/netspring-s1-$COMMIT_NAME"
    rm -rf "$WORKTREE"
    cd "$NETSPRING_ROOT"
    git worktree add "$WORKTREE" "$COMMIT" 2>&1 | head -3

    # Run S1 from spike directory
    OUTPUT_DIR="$OUTPUT_BASE/$COMMIT_NAME"
    mkdir -p "$OUTPUT_DIR"

    cd "$SPIKE_DIR"
    gradle run \
        -Dnetspring.root="$WORKTREE" \
        -Dbazel.cache="$BAZEL_CACHE" \
        -Doutput.dir="$OUTPUT_DIR" \
        > "$OUTPUT_DIR/run.log" 2>&1

    echo "  Exit code: $?"
    echo "  Log: $OUTPUT_DIR/run.log"

    # Clean up worktree
    cd "$NETSPRING_ROOT"
    git worktree remove "$WORKTREE" --force

    echo
done

echo "All commits tested. Results in $OUTPUT_BASE"
