#!/bin/bash
# Records gh and linear calls made by pr_context.sh
# Creates replay files in contracts/replay-format.md format

set -euo pipefail

if [ $# -ne 3 ]; then
  echo "Usage: $0 <pr-number> <replay-dir> <repo-dir>"
  exit 1
fi

PR_NUMBER="$1"
REPLAY_DIR="$2"
REPO_DIR="$3"

mkdir -p "$REPLAY_DIR"

# Create recording wrapper for gh
create_recorder() {
  local cli="$1"
  local output_file="$2"

  cat > "$REPLAY_DIR/../bin/${cli}-recorder" <<RECORDER_EOF
#!/bin/bash
# Recorder for $cli

set -euo pipefail

# Compute key
key_input="$cli"
for arg in "\$@"; do
  key_input="\${key_input}\$(printf '\\0')\${arg}"
done
key_input="\${key_input}\$(printf '\\0')"

key=\$(printf "%s" "\$key_input" | shasum -a 256 | awk '{print \$1}')

# Run the real CLI
stdout_tmp=\$(mktemp)
stderr_tmp=\$(mktemp)
set +e
/usr/bin/env $cli "\$@" > "\$stdout_tmp" 2> "\$stderr_tmp"
exit_code=\$?
set -e

# Read outputs
stdout_text=\$(cat "\$stdout_tmp")
stderr_text=\$(cat "\$stderr_tmp")

# Output to user
printf "%s" "\$stdout_text"
printf "%s" "\$stderr_text" >&2

# Escape for JSON
escape_json() {
  printf '%s' "\$1" | sed 's/\\\\/\\\\\\\\/g; s/"/\\\\"/g' | sed ':a;N;\$!ba;s/\\n/\\\\n/g'
}

# Record to JSONL
record=\$(cat <<JSON_EOF
{
  "v": 1,
  "cli": "$cli",
  "key": "\$key",
  "argv": [\$(printf '"%s"' "\$@" | sed 's/" "/", "/g')],
  "cwdRelative": ".",
  "stdin": null,
  "exit": \$exit_code,
  "stdout": {"text": "\$(escape_json "\$stdout_text")"},
  "stderr": {"text": "\$(escape_json "\$stderr_text")"},
  "recordedAt": "\$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "durationMs": 0
}
JSON_EOF
)

echo "\$record" >> "$output_file"

rm -f "\$stdout_tmp" "\$stderr_tmp"
exit \$exit_code
RECORDER_EOF

  chmod +x "$REPLAY_DIR/../bin/${cli}-recorder"
}

# Set up recorders
mkdir -p "$REPLAY_DIR/../bin"
create_recorder "gh" "$REPLAY_DIR/gh.jsonl"
create_recorder "linear" "$REPLAY_DIR/linear.jsonl"

# Add recorder dir to PATH
export PATH="$REPLAY_DIR/../bin:$PATH"

# Rename recorders to actual CLI names temporarily
mv "$REPLAY_DIR/../bin/gh-recorder" "$REPLAY_DIR/../bin/gh"
mv "$REPLAY_DIR/../bin/linear-recorder" "$REPLAY_DIR/../bin/linear"

# Run pr_context.sh in the repo
cd "$REPO_DIR"
~/.claude-optz/skills/code-review/scripts/pr_context.sh "$PR_NUMBER" --markdown

echo "Recording complete. Files:"
echo "  gh: $REPLAY_DIR/gh.jsonl ($(wc -l < "$REPLAY_DIR/gh.jsonl" || echo 0) records)"
echo "  linear: $REPLAY_DIR/linear.jsonl ($(wc -l < "$REPLAY_DIR/linear.jsonl" 2>/dev/null || echo 0) records)"
