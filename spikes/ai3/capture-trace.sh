#!/bin/bash
# Capture a stream-json trace with isolated settings (no personal MCP servers, hooks, or plugins)
# Usage: ./capture-trace.sh <scenario-name> <prompt> [--max-budget-usd=0.001]

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ $# -lt 2 ]; then
  echo "Usage: $0 <scenario-name> <prompt> [claude-flags...]"
  echo ""
  echo "Examples:"
  echo "  $0 normal-run 'Say hello'"
  echo "  $0 budget-exceeded 'Count to 100' --max-budget-usd=0.0001"
  echo "  $0 tool-use 'List files in current dir with ls'"
  exit 1
fi

SCENARIO="$1"
PROMPT="$2"
shift 2

# Remaining arguments are passed to claude
if [ $# -gt 0 ]; then
  CLAUDE_ARGS=("$@")
else
  CLAUDE_ARGS=()
fi

RUN_ID="${SCENARIO}-$(date +%s)"
RUN_DIR="$SCRIPT_DIR/runs/$RUN_ID"

echo "=== AI-3 Trace Capture: $SCENARIO ==="
echo "Run dir: $RUN_DIR"

# Create minimal run directory
mkdir -p "$RUN_DIR"/{control,config,work}

# Create minimal empty settings (just enough to prevent loading user config)
cat > "$RUN_DIR/control/settings.json" <<'EOF'
{
  "sandbox": {
    "enabled": false
  }
}
EOF

# Empty MCP config (no servers)
cat > "$RUN_DIR/control/mcp.json" <<'EOF'
{
  "mcpServers": {}
}
EOF

# Run claude with isolated config
cd "$RUN_DIR/work"

if [ ${#CLAUDE_ARGS[@]} -gt 0 ]; then
  echo "Running: claude -p \"$PROMPT\" ${CLAUDE_ARGS[*]}"
else
  echo "Running: claude -p \"$PROMPT\""
fi

# Use env vars to isolate from user config
if [ ${#CLAUDE_ARGS[@]} -gt 0 ]; then
  CLAUDE_CONFIG_DIR="$RUN_DIR/config" \
  CLAUDE_CODE_USE_VERTEX=1 \
  ANTHROPIC_VERTEX_PROJECT_ID=cmp-opal-dev-tbon \
  CLOUD_ML_REGION=global \
  CLAUDE_CODE_DISABLE_CLAUDE_MDS=1 \
    claude -p "$PROMPT" \
      --model claude-haiku-5-5 \
      --output-format stream-json \
      --verbose \
      --settings "$RUN_DIR/control/settings.json" \
      --setting-sources user \
      --mcp-config "$RUN_DIR/control/mcp.json" \
      --strict-mcp-config \
      --permission-mode dontAsk \
      --tools Bash,Read \
      "${CLAUDE_ARGS[@]}" \
      > "$RUN_DIR/trace.jsonl" 2> "$RUN_DIR/stderr.txt" || true
else
  CLAUDE_CONFIG_DIR="$RUN_DIR/config" \
  CLAUDE_CODE_USE_VERTEX=1 \
  ANTHROPIC_VERTEX_PROJECT_ID=cmp-opal-dev-tbon \
  CLOUD_ML_REGION=global \
  CLAUDE_CODE_DISABLE_CLAUDE_MDS=1 \
    claude -p "$PROMPT" \
      --model claude-haiku-5-5 \
      --output-format stream-json \
      --verbose \
      --settings "$RUN_DIR/control/settings.json" \
      --setting-sources user \
      --mcp-config "$RUN_DIR/control/mcp.json" \
      --strict-mcp-config \
      --permission-mode dontAsk \
      --tools Bash,Read \
      > "$RUN_DIR/trace.jsonl" 2> "$RUN_DIR/stderr.txt" || true
fi

echo ""
echo "Trace saved to: $RUN_DIR/trace.jsonl"
echo "Stderr saved to: $RUN_DIR/stderr.txt"

# Extract cost
COST=$(grep '"type":"result"' "$RUN_DIR/trace.jsonl" | grep -o '"total_cost_usd":[0-9.]*' | cut -d: -f2 || echo "0")
echo "Cost: \$${COST}"

echo ""
echo "To copy to fixtures: cp $RUN_DIR/trace.jsonl fixtures/stream-json/${SCENARIO}.jsonl"
