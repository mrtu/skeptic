#!/bin/bash
# Extract cost data from a stream-json trace

set -euo pipefail

TRACE="$1"

if [ ! -f "$TRACE" ]; then
  echo "Usage: $0 <trace.jsonl>"
  exit 1
fi

# Extract result event
RESULT=$(grep '"type":"result"' "$TRACE" | head -1)

if [ -z "$RESULT" ]; then
  echo "No result event found in trace"
  exit 1
fi

# Parse with jq
echo "$RESULT" | jq -r '{
  cost: .total_cost_usd,
  input_tokens: .usage.input_tokens,
  output_tokens: .usage.output_tokens,
  cache_create: .usage.cache_creation_input_tokens,
  cache_read: .usage.cache_read_input_tokens,
  stop_reason: .stop_reason
}'
