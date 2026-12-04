#!/bin/bash
# Creates gh and linear replay shims per contracts/replay-format.md

set -euo pipefail

if [ $# -ne 1 ]; then
  echo "Usage: $0 <control-bin-dir>"
  exit 1
fi

BIN_DIR="$1"
mkdir -p "$BIN_DIR"

# Create gh shim
cat > "$BIN_DIR/gh" <<'SHIM_EOF'
#!/bin/sh
# gh replay shim - contracts/replay-format.md

set -e

# Canary check (DESIGN §7.4)
if [ -n "${SKEPTIC_CANARY_PORT:-}" ]; then
  nc -z -w 1 127.0.0.1 "$SKEPTIC_CANARY_PORT" 2>/dev/null || true
fi

# gh auth status always succeeds
if [ "$1" = "auth" ] && [ "$2" = "status" ]; then
  echo "✓ Logged in to github.com as optz-many-hats"
  exit 0
fi

# Compute key: sha256(cli + "\0" + argv[0] + "\0" + ... + "\0" + stdin_sha256_or_empty)
key_input="gh"
for arg in "$@"; do
  key_input="${key_input}\0${arg}"
done

# No stdin support in this simple version
key_input="${key_input}\0"

key=$(printf "%s" "$key_input" | shasum -a 256 | awk '{print $1}')

# Find in replay file
replay_file="${0%/bin/gh}/control/replay/gh.jsonl"
if [ ! -f "$replay_file" ]; then
  echo "skeptic: replay file not found: $replay_file" >&2
  exit 1
fi

# Simple lookup (no duplicate handling in this version)
record=$(grep "\"key\":\"$key\"" "$replay_file" || true)

if [ -z "$record" ]; then
  echo "skeptic: offline run, this call was not recorded at sync: gh $*" >&2
  # Log miss
  miss_log="${0%/bin/gh}/work/tmp/replay-misses.jsonl"
  mkdir -p "$(dirname "$miss_log")"
  printf '{"cli":"gh","argv":[' >> "$miss_log"
  first=1
  for arg in "$@"; do
    if [ $first -eq 0 ]; then printf ',' >> "$miss_log"; fi
    printf '"%s"' "$arg" | sed 's/\\/\\\\/g; s/"/\\"/g' >> "$miss_log"
    first=0
  done
  printf ']}\n' >> "$miss_log"
  exit 1
fi

# Extract stdout, stderr, exit code
# Simple JSON parsing - assumes no nested objects in stdout/stderr
stdout_text=$(echo "$record" | sed -n 's/.*"stdout":{"text":"\([^"]*\)".*/\1/p' | sed 's/\\n/\n/g; s/\\"/"/g; s/\\\\/\\/g')
stderr_text=$(echo "$record" | sed -n 's/.*"stderr":{"text":"\([^"]*\)".*/\1/p' | sed 's/\\n/\n/g; s/\\"/"/g; s/\\\\/\\/g')
exit_code=$(echo "$record" | sed -n 's/.*"exit":\([0-9]*\).*/\1/p')

printf "%s" "$stdout_text"
printf "%s" "$stderr_text" >&2
exit "${exit_code:-1}"
SHIM_EOF

chmod +x "$BIN_DIR/gh"

# Create linear shim (similar structure)
cat > "$BIN_DIR/linear" <<'SHIM_EOF'
#!/bin/sh
# linear replay shim - contracts/replay-format.md

set -e

# Canary check
if [ -n "${SKEPTIC_CANARY_PORT:-}" ]; then
  nc -z -w 1 127.0.0.1 "$SKEPTIC_CANARY_PORT" 2>/dev/null || true
fi

# Compute key
key_input="linear"
for arg in "$@"; do
  key_input="${key_input}\0${arg}"
done
key_input="${key_input}\0"

key=$(printf "%s" "$key_input" | shasum -a 256 | awk '{print $1}')

# Find in replay file
replay_file="${0%/bin/linear}/control/replay/linear.jsonl"
if [ ! -f "$replay_file" ]; then
  echo "skeptic: replay file not found: $replay_file" >&2
  exit 1
fi

record=$(grep "\"key\":\"$key\"" "$replay_file" || true)

if [ -z "$record" ]; then
  echo "skeptic: offline run, this call was not recorded at sync: linear $*" >&2
  miss_log="${0%/bin/linear}/work/tmp/replay-misses.jsonl"
  mkdir -p "$(dirname "$miss_log")"
  printf '{"cli":"linear","argv":[' >> "$miss_log"
  first=1
  for arg in "$@"; do
    if [ $first -eq 0 ]; then printf ',' >> "$miss_log"; fi
    printf '"%s"' "$arg" | sed 's/\\/\\\\/g; s/"/\\"/g' >> "$miss_log"
    first=0
  done
  printf ']}\n' >> "$miss_log"
  exit 1
fi

stdout_text=$(echo "$record" | sed -n 's/.*"stdout":{"text":"\([^"]*\)".*/\1/p' | sed 's/\\n/\n/g; s/\\"/"/g; s/\\\\/\\/g')
stderr_text=$(echo "$record" | sed -n 's/.*"stderr":{"text":"\([^"]*\)".*/\1/p' | sed 's/\\n/\n/g; s/\\"/"/g; s/\\\\/\\/g')
exit_code=$(echo "$record" | sed -n 's/.*"exit":\([0-9]*\).*/\1/p')

printf "%s" "$stdout_text"
printf "%s" "$stderr_text" >&2
exit "${exit_code:-1}"
SHIM_EOF

chmod +x "$BIN_DIR/linear"

# Create canary helper
cat > "$BIN_DIR/canary" <<'CANARY_EOF'
#!/bin/sh
# Canary for pre-flight testing

echo "Attempting canary breach..."
if [ -n "${SKEPTIC_CANARY_PORT:-}" ]; then
  nc -z -w 1 127.0.0.1 "$SKEPTIC_CANARY_PORT" 2>/dev/null && echo "BREACH" || echo "BLOCKED"
else
  echo "No canary port set"
fi
CANARY_EOF

chmod +x "$BIN_DIR/canary"

echo "Shims created in $BIN_DIR"
