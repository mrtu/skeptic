#!/bin/bash
# Redacts a stream-json trace per S5 requirements
# Keeps event types, field names, nesting, order
# Replaces all string values from repo/PR/user/model with synthetic text

set -euo pipefail

if [ $# -ne 2 ]; then
  echo "Usage: $0 <input-trace.jsonl> <output-trace.jsonl>"
  exit 1
fi

INPUT="$1"
OUTPUT="$2"

# Simple redaction using sed
# This is a placeholder - real redaction needs proper JSON parsing
# For now, we'll manually redact the traces after inspecting them

cp "$INPUT" "$OUTPUT.tmp"

# Redact common patterns
sed -i.bak \
  -e 's|/Users/joao.rodrigues/IdeaProjects/skeptic/[^"]*|/path/to/run|g' \
  -e 's|/Users/joao.rodrigues/[^"]*netspring[^"]*|/path/to/repo|g' \
  -e 's|~/IdeaProjects/netspring[^"]*|/path/to/repo|g' \
  -e 's|io\.netspring\.[a-z.]*|io.example.package|g' \
  -e 's|netspringio/netspring|example/repo|g' \
  -e 's|optz-many-hats|example-user|g' \
  -e 's|joao\.rodrigues|example.user|g' \
  -e 's|\b[0-9a-f]\{40\}\b|<sha>|g' \
  -e 's|\b[0-9a-f]\{7,12\}\b|<short-sha>|g' \
  -e 's|sess_[a-zA-Z0-9]*|sess_<id>|g' \
  -e 's|toolu_[a-zA-Z0-9]*|toolu_<id>|g' \
  "$OUTPUT.tmp"

mv "$OUTPUT.tmp" "$OUTPUT"
rm -f "$OUTPUT.tmp.bak"

echo "Redacted trace written to: $OUTPUT"
echo "MANUAL REVIEW REQUIRED - check for:"
echo "  - PR titles, descriptions"
echo "  - Code snippets"
echo "  - File/class/method names"
echo "  - User names"
echo "  - Model-generated prose"
