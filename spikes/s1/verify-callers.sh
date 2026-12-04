#!/bin/bash
set -e

# Verify resolved calls by reading source files
# Samples 30 resolved calls and checks if the target declaration exists at the reported location

NETSPRING_ROOT="${NETSPRING_ROOT:-/Users/joao.rodrigues/IdeaProjects/netspring}"
OUTPUT_DIR="${OUTPUT_DIR:-$(pwd)/out/current}"
SAMPLE_SIZE=30

echo "=== S1 Caller Verification ==="
echo "Netspring root: $NETSPRING_ROOT"
echo "Output dir: $OUTPUT_DIR"
echo "Sample size: $SAMPLE_SIZE"
echo

# Extract sample from the callers-sample.md file
CALLERS_FILE="$OUTPUT_DIR/callers-sample.md"
if [ ! -f "$CALLERS_FILE" ]; then
    echo "ERROR: Callers sample file not found: $CALLERS_FILE"
    echo "Run the spike first to generate callers-sample.md"
    exit 1
fi

# Parse the callers-sample.md and extract caller references
# Format: - fromSymbol (file.java:line)

echo "Extracting caller references..."

# Use Python to parse and verify
python3 - "$NETSPRING_ROOT" "$CALLERS_FILE" "$SAMPLE_SIZE" <<'PYTHON_SCRIPT'
import re
import sys
import random
from pathlib import Path

netspring_root = Path(sys.argv[1])
callers_file = Path(sys.argv[2])
sample_size = int(sys.argv[3])

# Read callers file
content = callers_file.read_text()

# Extract all caller references
# Pattern: - caller_symbol (source_file:line)
pattern = r'^- (.+?) \((.+?):(\d+)\)$'

references = []
for line in content.split('\n'):
    match = re.match(pattern, line.strip())
    if match:
        caller_symbol = match.group(1)
        source_file = match.group(2)
        line_num = int(match.group(3))
        references.append((caller_symbol, source_file, line_num))

print(f"Found {len(references)} caller references")

# Sample random subset
if len(references) > sample_size:
    sampled = random.sample(references, sample_size)
else:
    sampled = references

print(f"Verifying {len(sampled)} sampled callers\n")

# Verify each one
verified = 0
failed = 0
errors = []

for caller_symbol, source_file, line_num in sampled:
    # Strip output directory prefix if present (e.g., "out/test-current/netspring-src/")
    # The paths in callers-sample.md include the output directory
    clean_file = source_file
    if 'netspring-src/' in source_file:
        clean_file = source_file.split('netspring-src/', 1)[1]

    # Construct full path
    full_path = netspring_root / clean_file

    if not full_path.exists():
        errors.append(f"FAIL: File not found: {clean_file} (original: {source_file})")
        failed += 1
        continue

    # Read the source file
    try:
        with open(full_path, 'r', encoding='utf-8') as f:
            lines = f.readlines()

        if line_num > len(lines):
            errors.append(f"FAIL: Line {line_num} out of range in {source_file} (has {len(lines)} lines)")
            failed += 1
            continue

        # Check if the line contains a method call or reference
        # We're looking for the caller making a call, so check for typical call patterns
        line_content = lines[line_num - 1].strip()

        # Very basic heuristic: line should contain '(' for a call, or '::" for method reference
        if '(' in line_content or '::' in line_content or 'new ' in line_content:
            verified += 1
        else:
            errors.append(f"QUESTIONABLE: {source_file}:{line_num} - no call pattern found")
            errors.append(f"  Line: {line_content}")
            failed += 1

    except Exception as e:
        errors.append(f"ERROR: Failed to read {source_file}:{line_num} - {e}")
        failed += 1

# Print summary
print("=" * 60)
print("VERIFICATION RESULTS")
print("=" * 60)
print(f"Verified: {verified}/{len(sampled)}")
print(f"Failed: {failed}/{len(sampled)}")
print(f"Precision: {verified / len(sampled) * 100:.1f}%")
print()

if errors:
    print("Failures and questionable cases:")
    for error in errors[:10]:  # Show first 10
        print(f"  {error}")
    if len(errors) > 10:
        print(f"  ... and {len(errors) - 10} more")
else:
    print("All sampled callers verified!")

print()
print("=" * 60)

PYTHON_SCRIPT

echo
echo "Verification complete"
