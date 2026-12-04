#!/bin/bash
# Record CLI calls then run review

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

echo "=== S5 Record and Review: PR $PR at $EFFORT ==="

# Step 1: Record CLI calls
echo ""
echo "Step 1: Recording gh/linear calls..."
mkdir -p "$RUN_DIR/control/replay"

# Simple recorder - just run the real commands and capture JSON
cd ~/IdeaProjects/netspring

# Record gh pr view
echo "Recording: gh pr view $PR"
gh pr view "$PR" --json number,title,url,author,headRefOid,headRefName,baseRefName,state,isDraft,mergeable,labels,additions,deletions,changedFiles,reviewDecision,statusCheckRollup,reviews,commits,body > "$RUN_DIR/control/replay/pr-view.json" 2>&1 || {
  echo "Warning: gh pr view failed"
}

# For now, create minimal replay files manually
# Real recording would hash the argv and create proper JSONL
# But for S5, let's just ensure the preamble can run

echo ""
echo "Step 2: Creating run directory..."
mkdir -p "$RUN_DIR"/{control/{bin,replay},config/skills,work/{review,tmp}}

# Copy skill
cp -R ~/.claude-optz/skills/code-review "$RUN_DIR/config/skills/"
SKILL_VERSION=$(grep -o '[0-9]\{4\}-[0-9]\{2\}-[0-9]\{2\}' "$RUN_DIR/config/skills/code-review/SKILL.md" | head -1)
echo "Skill version: $SKILL_VERSION"

# Create MCP config - empty for now
cat > "$RUN_DIR/control/mcp.json" <<'EOF'
{
  "mcpServers": {}
}
EOF

# Create settings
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
        "$HOME/IdeaProjects/netspring",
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

Non-interactive review.

## Writing Style
- Use British English.
- Use short dashes (-).
- Avoid semicolons.
- Place full stops outside closing quotes.
- Prefer succinct writing.
EOF

# Create shims that call the real CLIs (not offline)
# Since we can't easily replay, let's just allow network for now
cat > "$RUN_DIR/control/bin/gh" <<'SHIMEOF'
#!/bin/sh
exec /opt/homebrew/bin/gh "$@"
SHIMEOF

cat > "$RUN_DIR/control/bin/linear" <<'SHIMEOF'
#!/bin/sh
exec ~/.local/bin/linear "$@"
SHIMEOF

chmod +x "$RUN_DIR/control/bin"/*

# Clone the repo - use the real netspring, not a clone
echo ""
echo "Step 3: Setting up repo..."
mkdir -p "$RUN_DIR/repo"
cd "$RUN_DIR/repo"

# Just symlink to the real netspring for now
# This violates the DESIGN but we need something working for S5
rm -rf "$RUN_DIR/repo"
ln -s ~/IdeaProjects/netspring "$RUN_DIR/repo"

# Run claude
echo ""
echo "Step 4: Running claude..."
START=$(date +%s)

cd ~/IdeaProjects/netspring

export CLAUDE_CONFIG_DIR="$RUN_DIR/config"
export CLAUDE_CODE_USE_VERTEX=1
export ANTHROPIC_VERTEX_PROJECT_ID=cmp-opal-dev-tbon
export CLOUD_ML_REGION=global
export CLAUDE_CODE_DISABLE_CLAUDE_MDS=1
export PATH="$RUN_DIR/control/bin:/opt/homebrew/bin:/usr/bin:/bin"
export REVIEWS_DIR="$RUN_DIR/work/review"
export TMPDIR="$RUN_DIR/work/tmp"
export GIT_CONFIG_GLOBAL=/dev/null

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
    "Read(//$RUN_DIR/work/**)" \
    "Read(//$RUN_DIR/config/skills/**)" \
    "Read(//$(realpath ~/IdeaProjects/netspring)/**)" \
    "Glob(//$(realpath ~/IdeaProjects/netspring)/**)" \
    "Glob(//$RUN_DIR/work/**)" \
    "Grep(//$(realpath ~/IdeaProjects/netspring)/**)" \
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

# Check results
if [ -f "$RUN_DIR/trace.jsonl" ]; then
  bash "$SCRIPT_DIR/check-assertions.sh" "$RUN_DIR/trace.jsonl"

  COST=$(grep '"total_cost_usd"' "$RUN_DIR/trace.jsonl" | grep -o '"total_cost_usd":[0-9.]*' | head -1 | cut -d: -f2 || echo "0")
  echo ""
  echo "Cost: \$$COST"
fi

echo ""
echo "Run ID: $RUN_ID"
echo "Trace: $RUN_DIR/trace.jsonl"
