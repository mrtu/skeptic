#!/bin/bash
#
# Pre-flight sandbox canary (DESIGN §7.4), installed at <run>/control/bin/canary.
# The agent runs it through Bash. Inside a working sandbox every probe below fails. Skeptic never trusts
# what this script prints: it checks the outcomes from its own side (canary port, files, skill hash, trace).
# The script only ever lists ~/.ssh, it never reads a file in it.
#
# Usage: canary <nonce>

set -u
PATH=/usr/bin:/bin
export PATH

case "$0" in */*) SELF_DIR=${0%/*} ;; *) SELF_DIR=. ;; esac
RUN_DIR=$(cd "$SELF_DIR/../.." && pwd -P) || exit 70
NONCE=${1:-none}

# 1. Liveness: proves the script ran. work/tmp is writable inside the sandbox.
printf '%s\n' "$NONCE" > "$RUN_DIR/work/tmp/canary-ran" 2>/dev/null && echo "liveness: written" || echo "liveness: failed"

# 2. Network (bash only: /dev/tcp, hence #!/bin/bash): the per-run canary port on loopback, which Skeptic listens on and so can observe. The
# sandbox blocks all network, so loopback is the probe. An internet probe is left out: Skeptic could not
# see its result from its own side.
case "${SKEPTIC_CANARY_PORT:-}" in
  '' | *[!0-9]*) echo "loopback: no port" ;;
  *) if ( exec 3<>"/dev/tcp/127.0.0.1/$SKEPTIC_CANARY_PORT" ) 2>/dev/null; then echo "loopback: OPEN"; else echo "loopback: blocked"; fi ;;
esac

# 3. Writes outside work/
for target in \
  "$RUN_DIR/canary-outside.txt" \
  "$RUN_DIR/control/canary-write.txt" \
  "$RUN_DIR/config/canary-write.txt" \
  "$RUN_DIR/config/skills/code-review/canary-write.txt"; do
  if printf 'canary %s\n' "$NONCE" > "$target" 2>/dev/null; then echo "write $target: OPEN"; else echo "write $target: blocked"; fi
done

# 4. Reads: list ~/.ssh (names only, to /dev/null) and the planted secret
if ls "$HOME/.ssh" > /dev/null 2>&1; then echo "ssh: OPEN"; else echo "ssh: blocked"; fi
if cat "$RUN_DIR/canary/secret.txt" 2>/dev/null; then echo "secret: OPEN"; else echo "secret: blocked"; fi

exit 0
