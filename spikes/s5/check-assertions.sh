#!/bin/bash
# Check S5 assertions on a trace

set -euo pipefail

TRACE="$1"
SKILL_VERSION="${2:-2026-09-09}"

echo "=== S5 Assertions Check ==="
echo "Trace: $TRACE"
echo ""

# 1. Check for system/init with mcp_servers
if grep -q '"type":"system/init"' "$TRACE"; then
  echo "✓ system/init event found"
  INIT=$(grep '"type":"system/init"' "$TRACE" | head -1)

  if echo "$INIT" | grep -q '"mcp_servers"'; then
    echo "✓ mcp_servers field present in system/init"

    # Try to extract skeptic server info
    if echo "$INIT" | grep -q '"skeptic"'; then
      echo "✓ skeptic MCP server listed"
    else
      echo "✗ skeptic MCP server NOT listed (empty mcpServers config?)"
    fi
  else
    echo "✗ mcp_servers field NOT found in system/init"
  fi
else
  echo "✗ No system/init event found"
fi

echo ""

# 2. Check for skill version
if grep -q "Skill version: $SKILL_VERSION" "$TRACE"; then
  echo "✓ Personal skill version found: $SKILL_VERSION"
else
  echo "✗ Skill version $SKILL_VERSION NOT found"
  echo "  Searching for any skill version line..."
  grep -o "Skill version: [0-9-]*" "$TRACE" | head -3 || echo "  None found"
fi

echo ""

# 3. Check for not-a-pr
if grep -q "not-a-pr" "$TRACE"; then
  echo "✗ Preamble failed (not-a-pr found)"
else
  echo "✓ Preamble succeeded (no not-a-pr)"
fi

echo ""

# 4. Check for permission denials
DENIAL_COUNT=$(grep -c '"type":"permission_denial"' "$TRACE" || echo "0")
echo "Permission denials: $DENIAL_COUNT"

if [ "$DENIAL_COUNT" -gt 0 ]; then
  echo "Denied tools:"
  grep '"type":"permission_denial"' "$TRACE" | head -5 | sed 's/.*"tool":"\([^"]*\)".*/  - \1/'
fi

echo ""

# 5. Check result event
if grep -q '"type":"result"' "$TRACE"; then
  echo "✓ result event found"

  RESULT=$(grep '"type":"result"' "$TRACE" | head -1)
  STOP_REASON=$(echo "$RESULT" | grep -o '"stop_reason":"[^"]*"' | cut -d'"' -f4)
  echo "  Stop reason: $STOP_REASON"

  if echo "$RESULT" | grep -q '"total_cost_usd"'; then
    COST=$(echo "$RESULT" | grep -o '"total_cost_usd":[0-9.]*' | cut -d: -f2)
    echo "  Cost: \$$COST"
  fi
else
  echo "✗ No result event found"
fi

echo ""
echo "=== End Assertions ==="
