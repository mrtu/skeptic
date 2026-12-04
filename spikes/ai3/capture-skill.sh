#!/bin/bash
# Capture skill-loaded trace with Skill in --tools
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN_ID="skill-loaded-$(date +%s)"
RUN_DIR="$SCRIPT_DIR/runs/$RUN_ID"

echo "=== AI-3 Trace Capture: skill-loaded ==="
mkdir -p "$RUN_DIR"/{control,config/skills,work}

# Minimal settings
cat > "$RUN_DIR/control/settings.json" <<'EOF'
{
  "sandbox": {
    "enabled": false
  }
}
EOF

# Empty MCP
cat > "$RUN_DIR/control/mcp.json" <<'EOF'
{
  "mcpServers": {}
}
EOF

# Create a minimal test skill
mkdir -p "$RUN_DIR/config/skills/test-skill"
cat > "$RUN_DIR/config/skills/test-skill/SKILL.md" <<'EOF'
---
name: test-skill
---
Test skill for AI-3 fixture
EOF

cd "$RUN_DIR/work"

CLAUDE_CONFIG_DIR="$RUN_DIR/config" \
CLAUDE_CODE_USE_VERTEX=1 \
ANTHROPIC_VERTEX_PROJECT_ID=cmp-opal-dev-tbon \
CLOUD_ML_REGION=global \
CLAUDE_CODE_DISABLE_CLAUDE_MDS=1 \
  claude -p "Say hello" \
    --model claude-haiku-5-5 \
    --output-format stream-json \
    --verbose \
    --settings "$RUN_DIR/control/settings.json" \
    --setting-sources user \
    --mcp-config "$RUN_DIR/control/mcp.json" \
    --strict-mcp-config \
    --permission-mode dontAsk \
    --tools Bash,Read,Skill \
    > "$RUN_DIR/trace.jsonl" 2> "$RUN_DIR/stderr.txt" || true

COST=$(grep '"type":"result"' "$RUN_DIR/trace.jsonl" | grep -o '"total_cost_usd":[0-9.]*' | cut -d: -f2 || echo "0")
echo "Cost: \$${COST}"
echo "Trace: $RUN_DIR/trace.jsonl"
