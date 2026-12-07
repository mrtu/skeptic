#!/usr/bin/env python3
"""Stub of the skill's review_lint.py for the WF-2 tests. Same arguments and JSON output as the real one.

Errors (exit 1):
  R001  no metadata table (no "| Reviewed at head |" row)
  R002  no "## Findings", "## Review log" or "## Verdict" section
  R003  the file's "| Skill version |" row differs from --skill-version
  R004  --previous names a file that does not exist
Always a warning, so a test can see which history flag it got:
  W900  "history: previous=<file name>" or "history: none"

Test hook: a file containing TAMPER-AFTER-RUN makes this script overwrite the run's work/review copy of the file
it lints (it lints <run>/control/review-snapshot/<name>), standing in for a process that changes work/review after
the run ended. The handler must promote the snapshot, not work/review.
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
    history = "previous=" + os.path.basename(args.previous) if args.previous else "none"
    problems.append({"code": "W900", "severity": "W", "line": None, "message": "history: " + history})

    if "TAMPER-AFTER-RUN" in text:
        snapshot_dir = os.path.dirname(os.path.abspath(args.file))
        run = os.path.dirname(os.path.dirname(snapshot_dir))
        target = os.path.join(run, "work", "review", os.path.basename(args.file))
        with open(target, "w", encoding="utf-8") as f:
            f.write("tampered after the run\n")

    print(json.dumps(problems))
    return 1 if any(p["severity"] == "E" for p in problems) else 0


if __name__ == "__main__":
    sys.exit(main())
