#!/usr/bin/env bash
#
# make-repo.sh - Build a repository of fixtures/minispring for the analyse job test (WF-5).
#
# Usage: make-repo.sh <target-dir>
#
# - master: minispring, then a second commit that touches only README.md
# - PR 102 (refs/pull/102/head, branch pr102-branch) branches from the first commit, adds
#   Calculator#subtract(int,int), calls it from ExperimentController#updateExperiment and edits README.md, so the
#   merge-base with master is the first commit
# - manifest.json at the root of the target's .git directory: base, master and pr102.head SHAs
#
# Deterministic: fixed author, committer and dates, no global or system git config.

set -euo pipefail

TARGET="${1:-}"
if [ -z "$TARGET" ]; then
  echo "Usage: make-repo.sh <target-dir>" >&2
  exit 1
fi
if [ -e "$TARGET" ]; then
  echo "Error: $TARGET already exists" >&2
  exit 1
fi

HERE="$(cd "$(dirname "$0")" && pwd)"
MINISPRING="$HERE/../../minispring"

export GIT_CONFIG_GLOBAL=/dev/null
export GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME="Test Author"
export GIT_AUTHOR_EMAIL="author@example.com"
export GIT_COMMITTER_NAME="Test Committer"
export GIT_COMMITTER_EMAIL="committer@example.com"

commit() {
  export GIT_AUTHOR_DATE="$2"
  export GIT_COMMITTER_DATE="$2"
  git commit -q -m "$1"
}

mkdir -p "$TARGET"
cd "$TARGET"
git init -q --initial-branch=master
git config commit.gpgsign false

cp -R "$MINISPRING"/. .
git add -A
commit "Minispring" "2026-02-01T10:00:00Z"
BASE=$(git rev-parse HEAD)

git checkout -q -b pr102-branch
cat > polymon/overloads/Calculator.java <<'JAVA'
package io.example.polymon.overloads;

public class Calculator {
    // Overloaded methods
    public int add(int a, int b) {
        return a + b;
    }

    public double add(double a, double b) {
        return a + b;
    }

    public int add(int a, int b, int c) {
        return a + b + c;
    }

    public int subtract(int a, int b) {
        return add(a, -b);
    }
}
JAVA
CONTROLLER=polymon/rest/ExperimentController.java
CALL='        new io.example.polymon.overloads.Calculator().subtract((int) id, 1);'
awk -v call="$CALL" '{ print } /public ExperimentCompilable updateExperiment\(@PathVariable long id/ { print call }' \
  "$CONTROLLER" > "$CONTROLLER.new"
mv "$CONTROLLER.new" "$CONTROLLER"
grep -q 'subtract((int) id, 1)' "$CONTROLLER"
printf '\nUpdates subtract one.\n' >> README.md
git add -A
commit "Subtract on update" "2026-02-02T10:00:00Z"
HEAD_SHA=$(git rev-parse HEAD)
git update-ref refs/pull/102/head "$HEAD_SHA"

git checkout -q master
printf '\nIndexed by the WF-5 test.\n' >> README.md
git add -A
commit "Docs" "2026-02-03T10:00:00Z"
MASTER=$(git rev-parse HEAD)

cat > .git/manifest.json <<JSON
{"base": "$BASE", "master": "$MASTER", "pr102.head": "$HEAD_SHA"}
JSON
