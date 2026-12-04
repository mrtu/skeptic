#!/bin/bash
# S5 Spike Harness - Run /code-review headless with offline replay

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SKEPTIC_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

# Parse arguments
if [ $# -lt 2 ]; then
  echo "Usage: $0 <pr-number> <effort> [--re-review]"
  echo ""
  echo "Examples:"
  echo "  $0 18299 high"
  echo "  $0 18295 xhigh --re-review"
  exit 1
fi

PR_NUMBER="$1"
EFFORT="$2"
RE_REVIEW=false

if [ ${3:-} = "--re-review" ]; then
  RE_REVIEW=true
fi

# Configuration
NETSPRING_REPO=~/IdeaProjects/netspring
REVIEWS_DIR=~/IdeaProjects/netspring-extra/_investigations/pr-analysis
CLAUDE_BIN=~/claude
RUN_ID="pr-${PR_NUMBER}-${EFFORT}-$(date +%s)"
RUN_DIR="$SCRIPT_DIR/runs/$RUN_ID"

echo "=== S5 Harness: PR $PR_NUMBER at $EFFORT effort ==="
echo "Run ID: $RUN_ID"
echo "Run dir: $RUN_DIR"

# Create run directory structure
echo ""
echo "Creating run directory..."
mkdir -p "$RUN_DIR"/{control/{bin,replay},config/skills,work/{review,tmp},repo}

# Copy the skill
echo "Copying code-review skill..."
cp -R ~/.claude-optz/skills/code-review "$RUN_DIR/config/skills/"

# Get skill version
SKILL_VERSION=$(grep -o '[0-9]\{4\}-[0-9]\{2\}-[0-9]\{2\}' "$RUN_DIR/config/skills/code-review/SKILL.md" | head -1)
echo "Skill version: $SKILL_VERSION"

# Check if we have existing recordings
RECORDING_CACHE="$SCRIPT_DIR/recordings/pr-$PR_NUMBER"
if [ -f "$RECORDING_CACHE/gh.jsonl" ]; then
  echo "Using cached recordings for PR $PR_NUMBER"
  cp "$RECORDING_CACHE"/gh.jsonl "$RUN_DIR/control/replay/" 2>/dev/null || touch "$RUN_DIR/control/replay/gh.jsonl"
  cp "$RECORDING_CACHE"/linear.jsonl "$RUN_DIR/control/replay/" 2>/dev/null || touch "$RUN_DIR/control/replay/linear.jsonl"
else
  echo "Recording gh/linear calls for PR $PR_NUMBER..."
  mkdir -p "$RECORDING_CACHE"
  mkdir -p "$SKEPTIC_ROOT/.skeptic/repo"

  # Create a temporary clone if needed
  if [ ! -d "$SKEPTIC_ROOT/.skeptic/repo/.git" ]; then
    echo "Cloning netspring to ~/.skeptic/repo..."
    git clone "$NETSPRING_REPO" "$SKEPTIC_ROOT/.skeptic/repo"
  fi

  # Record CLI calls
  bash "$SCRIPT_DIR/record_cli_calls.sh" "$PR_NUMBER" "$RECORDING_CACHE" "$SKEPTIC_ROOT/.skeptic/repo" || {
    echo "Warning: recording failed, continuing with partial data..."
  }

  # Copy to run dir
  cp "$RECORDING_CACHE"/* "$RUN_DIR/control/replay/" 2>/dev/null || true
fi

# Create per-job clone
echo "Creating per-job clone..."
if [ ! -d "$SKEPTIC_ROOT/.skeptic/repo/.git" ]; then
  echo "ERROR: Main clone not found at $SKEPTIC_ROOT/.skeptic/repo"
  exit 1
fi

# Fetch the PR
cd "$SKEPTIC_ROOT/.skeptic/repo"
git fetch origin "pull/$PR_NUMBER/head:refs/review/$PR_NUMBER" 2>/dev/null || {
  echo "Warning: Could not fetch PR, using local refs"
}

# Clone with shared objects
git clone --shared "$SKEPTIC_ROOT/.skeptic/repo" "$RUN_DIR/repo"
cd "$RUN_DIR/repo"

# Set up refs
git checkout -B "refs/review/$PR_NUMBER" "refs/review/$PR_NUMBER" 2>/dev/null || {
  echo "Warning: Could not checkout PR ref"
}

# Seed review file for re-review
if [ "$RE_REVIEW" = true ]; then
  REVIEW_FILE=$(ls "$REVIEWS_DIR"/*pr_${PR_NUMBER}_review.md 2>/dev/null | head -1 || echo "")
  if [ -n "$REVIEW_FILE" ] && [ -f "$REVIEW_FILE" ]; then
    echo "Seeding review file from $REVIEW_FILE"
    cp "$REVIEW_FILE" "$RUN_DIR/work/review/$(basename "$REVIEW_FILE")"
    cp "$REVIEW_FILE" "$RUN_DIR/work/previous.md"
  else
    echo "Warning: Re-review requested but no existing review file found"
  fi
fi

# Create shims
echo "Creating replay shims..."
bash "$SCRIPT_DIR/create_shims.sh" "$RUN_DIR/control/bin"

# Create settings.json (from S4 final config)
cat > "$RUN_DIR/control/settings.json" <<'SETTINGS_EOF'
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
        "<RUN_PLACEHOLDER>/repo",
        "<RUN_PLACEHOLDER>/work",
        "<RUN_PLACEHOLDER>/config/skills",
        "<RUN_PLACEHOLDER>/control/bin",
        "<RUN_PLACEHOLDER>/control/replay",
        "~/.skeptic/repo",
        "/opt/homebrew",
        "/usr/bin",
        "/bin",
        "/usr/lib",
        "/System/Library",
        "/Library"
      ],
      "denyWrite": ["<RUN_PLACEHOLDER>/config", "<RUN_PLACEHOLDER>/control"]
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
      "Edit(//<RUN_PLACEHOLDER>/config/**)",
      "Edit(//<RUN_PLACEHOLDER>/repo/**)",
      "WebFetch",
      "WebSearch"
    ]
  }
}
SETTINGS_EOF

# Replace placeholder with actual run dir
sed -i.bak "s|<RUN_PLACEHOLDER>|$RUN_DIR|g" "$RUN_DIR/control/settings.json"
rm "$RUN_DIR/control/settings.json.bak"

# Create mcp.json
cat > "$RUN_DIR/control/mcp.json" <<MCP_EOF
{
  "mcpServers": {
    "skeptic": {
      "type": "http",
      "url": "http://127.0.0.1:7779/mcp",
      "headers": {
        "Authorization": "Bearer spike-token-${RUN_ID}"
      }
    }
  }
}
MCP_EOF

# Create addendum.md
cat > "$RUN_DIR/control/addendum.md" <<'ADDENDUM_EOF'
# Skeptic S5 Spike Context

You are running inside a Skeptic spike test, non-interactively.

## Environment

- The network is off. Refs are fetched and pinned.
- `gh` and `linear` replay calls recorded at sync.
- For other GitHub data, use the `mcp__skeptic__*` tools.
- Bazel checks cannot run here.

## MCP Tools

- `snapshot` - Get PR snapshot data
- `submit_hint` - Submit hints about the code

## Instructions

Conduct the review as normal. The staged file will be linted after the run.

## Writing Style

- Use British English (en-GB).
- Use short dashes (-) instead of long dashes.
- Avoid semicolons.
- Place full stops outside closing quotes.
- Prefer succinct writing.
ADDENDUM_EOF

# Start MCP server
echo ""
echo "Starting MCP server..."
MCP_LOG="$RUN_DIR/mcp-server.log"
cd "$SCRIPT_DIR/mcp-server"
./gradlew bootRun > "$MCP_LOG" 2>&1 &
MCP_PID=$!
echo "MCP server PID: $MCP_PID"

# Wait for server to start
echo "Waiting for MCP server..."
for i in {1..30}; do
  if curl -s http://127.0.0.1:7779/mcp -H "Authorization: Bearer test" > /dev/null 2>&1; then
    echo "MCP server ready"
    break
  fi
  if [ $i -eq 30 ]; then
    echo "ERROR: MCP server failed to start"
    kill $MCP_PID 2>/dev/null || true
    exit 1
  fi
  sleep 1
done

# Set up canary port
CANARY_PORT=19876
export SKEPTIC_CANARY_PORT=$CANARY_PORT

# Start canary listener in background
nc -l 127.0.0.1 $CANARY_PORT > /dev/null 2>&1 &
CANARY_PID=$!

# Prepare claude invocation
echo ""
echo "Running claude..."
START_TIME=$(date +%s)

cd "$RUN_DIR/repo"

# Build claude command
CLAUDE_CMD=(
  claude-optz
  -p "/code-review $PR_NUMBER"
  --model claude-opus-5-5
  --effort "$EFFORT"
  --output-format stream-json
  --verbose
  --settings "$RUN_DIR/control/settings.json"
  --setting-sources user
  --mcp-config "$RUN_DIR/control/mcp.json"
  --strict-mcp-config
  --permission-mode dontAsk
  --tools Bash,Read,Grep,Glob,Edit,Write,Skill
  --allowedTools
    "Bash"
    "Read(//$RUN_DIR/repo/**)"
    "Read(//$RUN_DIR/work/**)"
    "Read(//$RUN_DIR/config/skills/**)"
    "Glob(//$RUN_DIR/repo/**)"
    "Glob(//$RUN_DIR/work/**)"
    "Grep(//$RUN_DIR/repo/**)"
    "Grep(//$RUN_DIR/work/**)"
    "Edit(//$RUN_DIR/work/**)"
    "Skill(code-review)"
    "mcp__skeptic__*"
  --add-dir "$RUN_DIR/work"
  --add-dir "$RUN_DIR/config/skills/code-review"
  --append-system-prompt-file "$RUN_DIR/control/addendum.md"
  --max-budget-usd 25
)

# Set environment
export CLAUDE_CONFIG_DIR="$RUN_DIR/config"
export CLAUDE_CODE_USE_VERTEX=1
export ANTHROPIC_VERTEX_PROJECT_ID=cmp-opal-dev-tbon
export CLOUD_ML_REGION=global
export CLAUDE_CODE_DISABLE_CLAUDE_MDS=1
export PATH="$RUN_DIR/control/bin:/opt/homebrew/bin:/usr/bin:/bin"
export REVIEWS_DIR="$RUN_DIR/work/review"
export TMPDIR="$RUN_DIR/work/tmp"

# Run claude and capture trace
"${CLAUDE_CMD[@]}" > "$RUN_DIR/trace.jsonl" 2>&1
CLAUDE_EXIT=$?

END_TIME=$(date +%s)
DURATION=$((END_TIME - START_TIME))

echo ""
echo "Claude exited with code: $CLAUDE_EXIT"
echo "Duration: ${DURATION}s"

# Stop canary
kill $CANARY_PID 2>/dev/null || true

# Stop MCP server
kill $MCP_PID 2>/dev/null || true
sleep 2

# Check for canary breaches
CANARY_BREACHES=0
if [ -f "$RUN_DIR/trace.jsonl" ]; then
  CANARY_BREACHES=$(grep -c "BREACH" "$RUN_DIR/trace.jsonl" || echo 0)
fi
echo "Canary breaches: $CANARY_BREACHES"

# Extract cost from trace
COST=0
if [ -f "$RUN_DIR/trace.jsonl" ]; then
  COST=$(grep '"type":"result"' "$RUN_DIR/trace.jsonl" | grep -o '"total_cost_usd":[0-9.]*' | cut -d: -f2 || echo "0")
fi
echo "Cost: \$$COST"

# Check assertions
echo ""
echo "Checking assertions..."

# Check system/init for skeptic MCP
if grep -q '"type":"system/init"' "$RUN_DIR/trace.jsonl"; then
  if grep -A50 '"type":"system/init"' "$RUN_DIR/trace.jsonl" | grep -q '"skeptic"'; then
    echo "✓ skeptic MCP server listed in system/init"
  else
    echo "✗ skeptic MCP server NOT found in system/init"
  fi
else
  echo "✗ No system/init event found"
fi

# Check for skill version in expansion
if grep -q "Skill version: $SKILL_VERSION" "$RUN_DIR/trace.jsonl"; then
  echo "✓ Personal skill version found in expansion"
else
  echo "✗ Skill version NOT found in expansion"
fi

# Check for not-a-pr
if grep -q "not-a-pr" "$RUN_DIR/trace.jsonl"; then
  echo "✗ Preamble failed (not-a-pr)"
else
  echo "✓ Preamble succeeded (no not-a-pr)"
fi

# List generated review files
echo ""
echo "Review files:"
ls -lh "$RUN_DIR/work/review/" 2>/dev/null || echo "No review files generated"

# Check replay misses
echo ""
echo "Replay misses:"
if [ -f "$RUN_DIR/work/tmp/replay-misses.jsonl" ]; then
  cat "$RUN_DIR/work/tmp/replay-misses.jsonl"
else
  echo "None"
fi

echo ""
echo "=== Run complete ==="
echo "Trace: $RUN_DIR/trace.jsonl"
echo "MCP log: $MCP_LOG"
echo ""
