#!/bin/bash
# Capture denied-tool trace with tool denial in settings
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN_ID="denied-tool-$(date +%s)"
RUN_DIR="$SCRIPT_DIR/runs/$RUN_ID"

echo "=== AI-3 Trace Capture: denied-tool ==="
mkdir -p "$RUN_DIR"/{control,config,work}

# Settings with denied Bash(ls)
cp "$SCRIPT_DIR/denied-settings.json" "$RUN_DIR/control/settings.json"

# Empty MCP config
cat > "$RUN_DIR/control/mcp.json" <<'EOF'
{
  "mcpServers": {}
}
EOF

cd "$RUN_DIR/work"

CLAUDE_CONFIG_DIR="$RUN_DIR/config" \
CLAUDE_CODE_USE_VERTEX=1 \
ANTHROPIC_VERTEX_PROJECT_ID=cmp-opal-dev-tbon \
CLOUD_ML_REGION=global \
CLAUDE_CODE_DISABLE_CLAUDE_MDS=1 \
  claude -p "List files using ls" \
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

COST=$(grep '"type":"result"' "$RUN_DIR/trace.jsonl" | grep -o '"total_cost_usd":[0-9.]*' | cut -d: -f2 || echo "0")
echo "Cost: \$${COST}"
echo "Trace: $RUN_DIR/trace.jsonl"
