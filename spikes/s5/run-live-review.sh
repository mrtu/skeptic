#!/bin/bash
# Simplified live review runner for S5

set -euo pipefail

PR="${1:-}"
EFFORT="${2:-high}"

if [ -z "$PR" ]; then
  echo "Usage: $0 <pr-number> [effort]"
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN_ID="pr-${PR}-${EFFORT}-$(date +%s)"
RUN_DIR="$SCRIPT_DIR/runs/$RUN_ID"

echo "=== S5 Live Review: PR $PR at $EFFORT ==="
echo "Run dir: $RUN_DIR"

# Create structure
mkdir -p "$RUN_DIR"/{control/{bin,replay},config/skills,work/{review,tmp}}

# Copy skill
cp -R ~/.claude-optz/skills/code-review "$RUN_DIR/config/skills/"
SKILL_VERSION=$(grep -o '[0-9]\{4\}-[0-9]\{2\}-[0-9]\{2\}' "$RUN_DIR/config/skills/code-review/SKILL.md" | head -1)
echo "Skill version: $SKILL_VERSION"

# Create minimal MCP config (we'll skip the server for now to keep it simple)
cat > "$RUN_DIR/control/mcp.json" <<'EOF'
{
  "mcpServers": {}
}
EOF

# Create settings from S4
cat > "$RUN_DIR/control/settings.json" <<EOF
{
  "sandbox": {
    "enabled": true,
    "failIfUnavailable": true,
    "allowUnsandboxedCommands": false,
    "network": {
      "allowedDomains": [],
      "strictAllowlist": true,
      "allowLocalBinding": false
    },
    "filesystem": {
      "denyRead": ["~/"],
      "allowRead": [
        "$RUN_DIR/repo",
        "$RUN_DIR/work",
        "$RUN_DIR/config/skills",
        "$RUN_DIR/control/bin",
        "$RUN_DIR/control/replay",
        "$HOME/.skeptic/repo",
        "/opt/homebrew",
        "/usr/bin",
        "/bin",
        "/usr/lib",
        "/System/Library",
        "/Library"
      ],
      "denyWrite": ["$RUN_DIR/config", "$RUN_DIR/control"]
    }
  },
  "permissions": {
    "blockWritesOutsideWorkingDirectories": true,
    "deny": [
      "Read(~/.ssh/**)",
      "Read(~/.config/**)",
      "Read(~/.claude*/**)",
      "Glob(~/.ssh/**)",
      "Grep(~/.ssh/**)",
      "Edit(//$RUN_DIR/config/**)",
      "Edit(//$RUN_DIR/repo/**)",
      "WebFetch",
      "WebSearch"
    ]
  }
}
EOF

# Create addendum
cat > "$RUN_DIR/control/addendum.md" <<'EOF'
# Skeptic S5 Spike

Non-interactive review. The network is off. `gh` and `linear` replay recorded calls.

## Writing Style
- Use British English (en-GB).
- Use short dashes (-) instead of long dashes.
- Avoid semicolons.
- Place full stops outside closing quotes.
- Prefer succinct writing.
EOF

# Create dummy shims that just fail - we'll test without network first
cat > "$RUN_DIR/control/bin/gh" <<'SHIMEOF'
#!/bin/sh
if [ "$1" = "auth" ] && [ "$2" = "status" ]; then
  echo "✓ Logged in to github.com as optz-many-hats"
  exit 0
fi
echo "skeptic: offline shim - this call needs recording" >&2
exit 1
SHIMEOF

chmod +x "$RUN_DIR/control/bin/gh"

cp "$RUN_DIR/control/bin/gh" "$RUN_DIR/control/bin/linear"

# Create per-job clone
echo "Creating per-job clone..."
mkdir -p ~/.skeptic
if [ ! -d ~/.skeptic/repo/.git ]; then
  echo "Cloning netspring to ~/.skeptic/repo..."
  git clone ~/IdeaProjects/netspring ~/.skeptic/repo
fi

cd ~/.skeptic/repo
git fetch origin "pull/$PR/head:refs/review/$PR" 2>&1 || echo "Warning: fetch may have failed"

git clone --shared ~/.skeptic/repo "$RUN_DIR/repo"
cd "$RUN_DIR/repo"

# Delete .claude/ and .mcp.json from working tree
rm -rf .claude .mcp.json

# Try to checkout the PR ref
git checkout -B "review-$PR" "refs/review/$PR" 2>&1 || {
  echo "Warning: Could not checkout PR ref, using current state"
}

# Run claude
echo ""
echo "Running claude..."
START=$(date +%s)

cd "$RUN_DIR/repo"

export CLAUDE_CONFIG_DIR="$RUN_DIR/config"
export CLAUDE_CODE_USE_VERTEX=1
export ANTHROPIC_VERTEX_PROJECT_ID=cmp-opal-dev-tbon
export CLOUD_ML_REGION=global
export CLAUDE_CODE_DISABLE_CLAUDE_MDS=1
export PATH="$RUN_DIR/control/bin:/opt/homebrew/bin:/usr/bin:/bin"
export REVIEWS_DIR="$RUN_DIR/work/review"
export TMPDIR="$RUN_DIR/work/tmp"

# Simpler invocation - use full path to claude binary
~/.local/bin/claude \
  -p "/code-review $PR" \
  --model claude-opus-5-5 \
  --effort "$EFFORT" \
  --output-format stream-json \
  --verbose \
  --settings "$RUN_DIR/control/settings.json" \
  --setting-sources user \
  --mcp-config "$RUN_DIR/control/mcp.json" \
  --strict-mcp-config \
  --permission-mode dontAsk \
  --tools Bash,Read,Grep,Glob,Edit,Write,Skill \
  --allowedTools \
    Bash \
    "Read(//$RUN_DIR/repo/**)" \
    "Read(//$RUN_DIR/work/**)" \
    "Read(//$RUN_DIR/config/skills/**)" \
    "Glob(//$RUN_DIR/repo/**)" \
    "Glob(//$RUN_DIR/work/**)" \
    "Grep(//$RUN_DIR/repo/**)" \
    "Grep(//$RUN_DIR/work/**)" \
    "Edit(//$RUN_DIR/work/**)" \
    "Skill(code-review)" \
  --add-dir "$RUN_DIR/work" \
  --add-dir "$RUN_DIR/config/skills/code-review" \
  --append-system-prompt-file "$RUN_DIR/control/addendum.md" \
  --max-budget-usd 25 \
  > "$RUN_DIR/trace.jsonl" 2>&1

EXIT=$?
END=$(date +%s)
DURATION=$((END - START))

echo ""
echo "Exit code: $EXIT"
echo "Duration: ${DURATION}s"

# Extract cost
if [ -f "$RUN_DIR/trace.jsonl" ]; then
  COST=$(grep '"type":"result"' "$RUN_DIR/trace.jsonl" | grep -o '"total_cost_usd":[0-9.]*' | cut -d: -f2 || echo "0")
  echo "Cost: \$$COST"

  # Check for skill version
  if grep -q "Skill version: $SKILL_VERSION" "$RUN_DIR/trace.jsonl"; then
    echo "✓ Personal skill loaded"
  else
    echo "✗ Skill version not found"
  fi

  # Check for not-a-pr
  if grep -q "not-a-pr" "$RUN_DIR/trace.jsonl"; then
    echo "✗ Preamble failed (not-a-pr)"
  else
    echo "✓ Preamble succeeded"
  fi

  # List reviews
  echo ""
  echo "Review files:"
  ls -lh "$RUN_DIR/work/review/" 2>/dev/null || echo "None"
fi

echo ""
echo "Trace saved to: $RUN_DIR/trace.jsonl"
echo "Run ID: $RUN_ID"
