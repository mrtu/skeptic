#!/usr/bin/env python3
"""Stub of the skill's review_lint.py for the WF-2 tests. Same arguments and JSON output as the real one.

Errors (exit 1):
  R001  no metadata table (no "| Reviewed at head |" row)
  R002  no "## Findings", "## Review log" or "## Verdict" section
  R003  the file's "| Skill version |" row differs from --skill-version
  R004  --previous names a file that does not exist
Always two warnings, so a test can see what the linter was given:
  W900  "history: previous=<file name>" or "history: none"
  W901  "file: <absolute path of the linted file>"

Test markers, anywhere in the linted file:
  MANY-VIOLATIONS    3000 more R005 errors, so the output is far over what a repair prompt or a reason may carry
  MODIFY-LINT-INPUT  appends a line to the linted file, standing in for something that changes it while lint runs
  LINT-CRASH         a traceback on stderr and exit 3 with no JSON, as when the real script breaks
"""
import argparse
import json
import os
import re
import sys


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("file")
    parser.add_argument("--pr", required=True)
    parser.add_argument("--skill-version", required=True)
    parser.add_argument("--previous")
    parser.add_argument("--no-previous", action="store_true")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()
    if bool(args.previous) == bool(args.no_previous):
        print("exactly one of --previous and --no-previous", file=sys.stderr)
        return 2

    with open(args.file, encoding="utf-8") as f:
        text = f.read()

    if "LINT-CRASH" in text:
        print("Traceback (most recent call last):\n  RuntimeError: the stub was told to crash", file=sys.stderr)
        return 3

    problems = []
    if "| Reviewed at head |" not in text:
        problems.append({"code": "R001", "severity": "E", "line": 1, "message": "no metadata table"})
    for section in ("## Findings", "## Review log", "## Verdict"):
        if section not in text:
            problems.append({"code": "R002", "severity": "E", "line": None, "message": "no " + section + " section"})
    version = re.search(r"^\| Skill version \| ([^|]+?) \|", text, re.MULTILINE)
    if version and version.group(1).strip() != args.skill_version:
        problems.append({"code": "R003", "severity": "E", "line": None,
                         "message": "skill version " + version.group(1).strip() + " is not " + args.skill_version})
    if args.previous and not os.path.isfile(args.previous):
        problems.append({"code": "R004", "severity": "E", "line": None, "message": "no previous file"})
    if "MANY-VIOLATIONS" in text:
        for i in range(3000):
            problems.append({"code": "R005", "severity": "E", "line": i + 1,
                             "message": "violation number %d of a very long list of lint violations" % (i + 1)})
    history = "previous=" + os.path.basename(args.previous) if args.previous else "none"
    problems.append({"code": "W900", "severity": "W", "line": None, "message": "history: " + history})
    problems.append({"code": "W901", "severity": "W", "line": None,
                     "message": "file: " + os.path.abspath(args.file)})

    if "MODIFY-LINT-INPUT" in text:
        with open(args.file, "a", encoding="utf-8") as f:
            f.write("\nchanged while lint ran\n")

    print(json.dumps(problems))
    return 1 if any(p["severity"] == "E" for p in problems) else 0


if __name__ == "__main__":
    sys.exit(main())
