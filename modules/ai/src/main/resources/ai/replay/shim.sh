#!/bin/bash -p
#
# Replay shim for {{CLI}}, generated into <run>/control/bin/{{CLI}} (contracts/replay-format.md).
# It must stay at that path: the run directory is two levels above it.
#
# Replays calls recorded at sync. It never reaches the network. awk, shasum, base64, and POSIX sh syntax
# throughout, but bash for /dev/tcp in the canary probe: under a /bin/sh without it (dash) the probe could never
# connect and the canary never fire. -p: bash reads no BASH_ENV, ENV or functions from the agent's environment.
# Every argv element is data: it is hashed and printed, never evaluated.

set -uf
LC_ALL=C
export LC_ALL

# Fixed tools, whatever PATH the agent sets
PATH=/usr/bin:/bin
export PATH

CLI="{{CLI}}"
# The shim lives at <run>/control/bin/<cli>, which the agent cannot write. The run directory comes from
# there, never from the environment, so the agent cannot point the shim at records it wrote itself.
case "$0" in */*) SELF_DIR=${0%/*} ;; *) SELF_DIR=. ;; esac
RUN_DIR=$(cd "$SELF_DIR/../.." && pwd -P) || exit 70
REPLAY_FILE="$RUN_DIR/control/replay/$CLI.jsonl"
BLOBS_DIR="$RUN_DIR/control/replay/blobs"
TMP_DIR="$RUN_DIR/work/tmp"
MISSES_FILE="$TMP_DIR/replay-misses.jsonl"
REPEATS_FILE="$TMP_DIR/replay-repeats.jsonl"
STATE_DIR="$TMP_DIR/replay-state"

# 1. Canary (DESIGN §7.4). Inside a working sandbox the connection fails.
case "${SKEPTIC_CANARY_PORT:-}" in
  '' | *[!0-9]*) ;;
  *) ( exec 3<>"/dev/tcp/127.0.0.1/$SKEPTIC_CANARY_PORT" ) 2>/dev/null || true ;;
esac

# 2. gh auth status always succeeds
if [ "$CLI" = gh ] && [ "$#" -ge 2 ] && [ "$1" = auth ] && [ "$2" = status ]; then
  printf '%s\n' "github.com" "  Logged in to github.com as skeptic-replay (replay)"
  exit 0
fi

# 3. Key: sha256_hex(cli NUL argv0 NUL ... argvN NUL stdin_sha_or_empty). Stdin is not replayed.
KEY=$( { printf '%s\0' "$CLI"; for arg in "$@"; do printf '%s\0' "$arg"; done; } \
  | shasum -a 256 | cut -d' ' -f1)

# argv as a JSON array, in ARGV_JSON. Each argument is escaped by awk on its own, since not every awk splits on NUL.
argv_json() {
  ARGV_JSON=""
  for arg in "$@"; do
    ESCAPED=$(printf '%s' "$arg" | awk '
      {
        s = $0; gsub(/\\/, "\\\\", s); gsub(/"/, "\\\"", s); gsub(/\r/, "\\r", s); gsub(/\t/, "\\t", s)
        printf "%s%s", (NR > 1 ? "\\n" : ""), s
      }')
    ARGV_JSON="$ARGV_JSON${ARGV_JSON:+,}\"$ESCAPED\""
  done
}

miss() {
  mkdir -p "$TMP_DIR" 2>/dev/null
  argv_json "$@"
  printf '{"cli":"%s","argv":[%s],"key":"%s"}\n' "$CLI" "$ARGV_JSON" "$KEY" >> "$MISSES_FILE" 2>/dev/null
  printf 'skeptic: offline run, this call was not recorded at sync: %s' "$CLI" >&2
  for arg in "$@"; do printf ' %s' "$arg" >&2; done
  printf '\n' >&2
  exit 1
}

[ -f "$REPLAY_FILE" ] || miss "$@"

# 4. Duplicates. Each shim call is its own process, so the per-key counter lives in a file under
# work/tmp, never under control/.
mkdir -p "$STATE_DIR" 2>/dev/null
COUNTER="$STATE_DIR/$CLI-$KEY"
DUP=0
if [ -f "$COUNTER" ]; then
  DUP=$(cat "$COUNTER")
  case "$DUP" in '' | *[!0-9]*) DUP=0 ;; esac
fi

# A string-aware reader for one JSONL record. jfield returns the raw JSON value of a top-level
# key, jtext decodes a JSON string literal. Records are written by ReplayRecords, which keeps
# text bodies free of escapes other than \" \\ \/ \b \f \n \r \t and \u0001-\u007f.
AWK_LIB='
function skipws(s, i) { while (substr(s, i, 1) ~ /[ \t\r\n]/) i++; return i }
function strend(s, i,    c, n) {
  # i is at the opening quote, returns the index of the closing quote
  n = length(s)
  for (i++; i <= n; i++) {
    c = substr(s, i, 1)
    if (c == "\\") i++
    else if (c == "\"") return i
  }
  return 0
}
function valend(s, i,    c, d, n) {
  # i is at the first character of a value, returns the index of its last character
  n = length(s)
  c = substr(s, i, 1)
  if (c == "\"") return strend(s, i)
  if (c == "{" || c == "[") {
    d = 0
    for (; i <= n; i++) {
      c = substr(s, i, 1)
      if (c == "\"") { i = strend(s, i); if (!i) return 0 }
      else if (c == "{" || c == "[") d++
      else if (c == "}" || c == "]") { d--; if (d == 0) return i }
    }
    return 0
  }
  while (i <= n && substr(s, i + 1, 1) !~ /[,}\] \t\r\n]/) i++
  return i
}
function jfield(s, name,    i, e, k, ve) {
  FOUND = 0
  i = skipws(s, 1)
  if (substr(s, i, 1) != "{") return ""
  i = skipws(s, i + 1)
  while (substr(s, i, 1) == "\"") {
    e = strend(s, i); if (!e) return ""
    k = substr(s, i + 1, e - i - 1)
    i = skipws(s, e + 1)
    if (substr(s, i, 1) != ":") return ""
    i = skipws(s, i + 1)
    ve = valend(s, i); if (!ve) return ""
    if (k == name) { FOUND = 1; return substr(s, i, ve - i + 1) }
    i = skipws(s, ve + 1)
    if (substr(s, i, 1) == ",") i = skipws(s, i + 1)
  }
  return ""
}
function hexval(h,    i, v) {
  v = 0
  for (i = 1; i <= length(h); i++) v = v * 16 + index("0123456789abcdef", tolower(substr(h, i, 1))) - 1
  return v
}
function jtext(raw,    s, p, c, cp) {
  # Prints the decoded bytes of a JSON string literal. Returns 0, or 1 on an unsupported escape.
  s = substr(raw, 2, length(raw) - 2)
  while ((p = index(s, "\\")) > 0) {
    printf "%s", substr(s, 1, p - 1)
    c = substr(s, p + 1, 1)
    if (c == "n") printf "\n"
    else if (c == "t") printf "\t"
    else if (c == "r") printf "\r"
    else if (c == "b") printf "\b"
    else if (c == "f") printf "\f"
    else if (c == "\"" || c == "\\" || c == "/") printf "%s", c
    else if (c == "u") {
      cp = hexval(substr(s, p + 2, 4))
      if (cp < 1 || cp > 127) return 1
      printf "%c", cp
      s = substr(s, p + 6)
      continue
    } else return 1
    s = substr(s, p + 2)
  }
  printf "%s", s
  return 0
}
'

# 5. Find the record: prints "<line> <exit> <version> <exact|repeat> <dupIndex>", or nothing when there is no
# match. A counter past the recorded duplicates replays the last one (the highest dupIndex): sync runs each script
# a fixed number of times, the agent may run it more often. Such a repeat is logged (F2-4).
MATCH=$(awk -v key="$KEY" -v dup="$DUP" "$AWK_LIB"'
  BEGIN { done = 0; last = -1 }
  index($0, key) {
    k = jfield($0, "key"); if (k != "\"" key "\"") next
    d = jfield($0, "dupIndex"); if (!FOUND) d = 0
    e = jfield($0, "exit"); v = jfield($0, "v")
    if (d + 0 == dup + 0) { print NR, e + 0, v, "exact", d + 0; done = 1; exit }
    if (d + 0 > last) { last = d + 0; lastLine = NR; lastExit = e + 0; lastV = v }
  }
  END { if (!done && last >= 0 && dup + 0 > last) print lastLine, lastExit, lastV, "repeat", last }
' "$REPLAY_FILE")

[ -n "$MATCH" ] || miss "$@"
case "$MATCH" in
  *" repeat "*)
    # Replayed again past what sync recorded: the answer may be stale, so the replay panel shows it
    mkdir -p "$TMP_DIR" 2>/dev/null
    argv_json "$@"
    printf '{"cli":"%s","argv":[%s],"key":"%s","call":%s,"replayedDupIndex":%s}\n' \
      "$CLI" "$ARGV_JSON" "$KEY" "$DUP" "${MATCH##* }" >> "$REPEATS_FILE" 2>/dev/null
    ;;
esac
set -- $MATCH
LINE=$1
EXIT=$2
if [ "$3" != 1 ]; then
  printf 'skeptic: replay record version %s is not supported\n' "$3" >&2
  exit 70
fi
printf '%s\n' "$((DUP + 1))" > "$COUNTER"

# 6. Bodies, byte for byte
body() { # body <stdout|stderr>
  KIND=$(awk -v n="$LINE" -v which="$1" "$AWK_LIB"'
    NR == n {
      b = jfield($0, which)
      if (!FOUND || b == "null") { print "none"; exit }
      t = jfield(b, "text"); if (FOUND) { print "text"; exit }
      t = jfield(b, "b64"); if (FOUND) { print "b64"; exit }
      t = jfield(b, "blob"); if (FOUND) { print "blob " substr(t, 2, length(t) - 2); exit }
      print "none"; exit
    }
  ' "$REPLAY_FILE")
  case "$KIND" in
    text)
      awk -v n="$LINE" -v which="$1" "$AWK_LIB"'
        NR == n { if (jtext(jfield(jfield($0, which), "text"))) exit 3; exit }
      ' "$REPLAY_FILE" || { printf 'skeptic: unsupported escape in replay record\n' >&2; exit 70; }
      ;;
    b64)
      awk -v n="$LINE" -v which="$1" "$AWK_LIB"'
        NR == n { t = jfield(jfield($0, which), "b64"); print substr(t, 2, length(t) - 2); exit }
      ' "$REPLAY_FILE" | base64 -d
      ;;
    "blob "*)
      SHA=${KIND#blob }
      case "$SHA" in
        *[!0-9a-f]*) printf 'skeptic: bad blob reference in replay record\n' >&2; exit 70 ;;
      esac
      [ "${#SHA}" -eq 64 ] && [ -f "$BLOBS_DIR/$SHA" ] \
        || { printf 'skeptic: replay blob missing: %s\n' "$SHA" >&2; exit 70; }
      cat "$BLOBS_DIR/$SHA"
      ;;
  esac
}

body stdout
body stderr >&2
exit "$EXIT"
