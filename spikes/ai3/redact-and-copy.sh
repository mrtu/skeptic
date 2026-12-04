#!/bin/bash
# Redact and copy traces to fixtures
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FIXTURES_DIR="$SCRIPT_DIR/../../fixtures/stream-json"

echo "=== Redacting and copying traces to fixtures ==="

for run_dir in "$SCRIPT_DIR"/runs/*; do
    if [ ! -d "$run_dir" ]; then
        continue
    fi

    trace="$run_dir/trace.jsonl"
    if [ ! -f "$trace" ]; then
        echo "Skipping $run_dir - no trace.jsonl"
        continue
    fi

    # Extract scenario name from run directory
    scenario=$(basename "$run_dir" | sed -E 's/-[0-9]+$//')
    output="$FIXTURES_DIR/${scenario}.jsonl"

    echo "Processing: $scenario"
    echo "  From: $trace"
    echo "  To:   $output"

    # Redact:
    # - Paths: /Users/... -> /path/to/run
    # - UUIDs: use test- prefix
    # - Session IDs: test-session-123
    # - Message IDs: msg_test_123, req_test_123
    # - Timestamps: normalize to 2026-12-04T12:00:00.000Z
    # - Project IDs: test-project

    sed -E \
        -e 's|/Users/[^/]+/IdeaProjects/skeptic/[^/]+/[^/]+/[^/]+/[^/]+/[^/]+/[^"]*|/path/to/run|g' \
        -e 's|/Users/[^"]+|/path/to/run|g' \
        -e 's|"session_id":"[^"]+"|"session_id":"test-session-123"|g' \
        -e 's|"uuid":"[^"]+"|"uuid":"test-uuid-456"|g' \
        -e 's|"id":"msg_[^"]+"|"id":"msg_test_123"|g' \
        -e 's|"request_id":"req_[^"]+"|"request_id":"req_test_123"|g' \
        -e 's|"hook_id":"[^"]+"|"hook_id":"test-hook-789"|g' \
        -e 's|"tool_use_id":"[^"]+"|"tool_use_id":"toolu_test_456"|g' \
        -e 's|"timestamp":"[^"]+"|"timestamp":"2026-12-04T12:00:00.000Z"|g' \
        -e 's|cmp-opal-dev-tbon|test-project|g' \
        -e 's|/tmp/cc-socks/[^"]+|/tmp/cc-socks/test.sock|g' \
        "$trace" > "$output"

    echo "  ✓ Redacted and copied"
done

echo ""
echo "Done! Check fixtures/stream-json/"
