#!/usr/bin/env bash
#
# make-repo.sh - Build a deterministic repository for testing.
#
# Usage: make-repo.sh <target-dir>
#
# Creates a small Java project with:
# - master branch with a few commits
# - PR 101 with base and head, including edits, adds, renames, deletes, binary file, no-newline file
# - PR 102 stacked on PR 101
# - Re-review head (PR 101 + 1 commit)
# - Rebase-only head (PR 101 rebased onto newer master)
# - GitHub-style refs refs/pull/101/head and refs/pull/102/head
#
# Determinism: Sets GIT_AUTHOR_NAME, GIT_AUTHOR_EMAIL, GIT_AUTHOR_DATE,
# GIT_COMMITTER_NAME, GIT_COMMITTER_EMAIL, GIT_COMMITTER_DATE to fixed values.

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

# Isolate git config from global settings
export GIT_CONFIG_GLOBAL=/dev/null
export GIT_CONFIG_NOSYSTEM=1

# Deterministic committer and author
export GIT_AUTHOR_NAME="Test Author"
export GIT_AUTHOR_EMAIL="author@example.com"
export GIT_COMMITTER_NAME="Test Committer"
export GIT_COMMITTER_EMAIL="committer@example.com"

# Helper to make a commit with a specific timestamp
make_commit() {
  local msg="$1"
  local date="$2"
  export GIT_AUTHOR_DATE="$date"
  export GIT_COMMITTER_DATE="$date"
  git commit -m "$msg"
}

# Create target directory and initialize repo
mkdir -p "$TARGET"
cd "$TARGET"
git init -q --initial-branch=master
git config user.name "Test Committer"
git config user.email "committer@example.com"

# Disable GPG signing for determinism
git config commit.gpgsign false
git config tag.gpgsign false

# --- Master branch commits ---

# Commit 1: Initial Java project structure
mkdir -p src/main/java/io/example/core
cat > src/main/java/io/example/core/Calculator.java <<'EOF'
package io.example.core;

public class Calculator {
    public int add(int a, int b) {
        return a + b;
    }

    public int multiply(int a, int b) {
        return a * b;
    }
}
EOF

cat > .gitignore <<'EOF'
*.class
target/
.idea/
EOF

git add .
make_commit "Initial commit" "2026-01-01T10:00:00Z"
MASTER_1=$(git rev-parse HEAD)

# Commit 2: Add a utility class
mkdir -p src/main/java/io/example/util
cat > src/main/java/io/example/util/StringHelper.java <<'EOF'
package io.example.util;

public class StringHelper {
    public static String toUpperCase(String input) {
        if (input == null) {
            return null;
        }
        return input.toUpperCase();
    }
}
EOF

git add .
make_commit "Add StringHelper utility" "2026-01-02T10:00:00Z"
MASTER_2=$(git rev-parse HEAD)

# Commit 3: Add a config file
cat > config.properties <<'EOF'
app.name=Example App
app.version=1.0
EOF

git add .
make_commit "Add config file" "2026-01-03T10:00:00Z"
MASTER_3=$(git rev-parse HEAD)

# Commit 4: Add a file that will be deleted in the PR (for testing deletions)
mkdir -p docs/archive
cat > docs/archive/OLD_DESIGN.md <<'EOF'
# Old Design (Deprecated)

This design document is no longer used.

## Background

...
EOF
git add docs/archive/OLD_DESIGN.md
make_commit "Add old design doc" "2026-01-05T12:00:00Z"
MASTER_4=$(git rev-parse HEAD)

# --- PR 101: base and head ---

# PR 101 base = MASTER_4 (includes the file we'll delete)
PR101_BASE="$MASTER_4"

# Create PR 101 branch from MASTER_4
git checkout -q -b pr101-branch "$MASTER_4"

# Edit: Modify Calculator
cat > src/main/java/io/example/core/Calculator.java <<'EOF'
package io.example.core;

public class Calculator {
    public int add(int a, int b) {
        return a + b;
    }

    public int subtract(int a, int b) {
        return a - b;
    }

    public int multiply(int a, int b) {
        return a * b;
    }
}
EOF

git add src/main/java/io/example/core/Calculator.java
make_commit "Add subtract method to Calculator" "2026-01-04T10:00:00Z"

# Add: New file
mkdir -p src/main/java/io/example/model
cat > src/main/java/io/example/model/User.java <<'EOF'
package io.example.model;

public class User {
    private final String username;
    private final String email;

    public User(String username, String email) {
        this.username = username;
        this.email = email;
    }

    public String getUsername() {
        return username;
    }

    public String getEmail() {
        return email;
    }
}
EOF

git add src/main/java/io/example/model/User.java
make_commit "Add User model class" "2026-01-05T10:00:00Z"

# Rename: Move and significantly edit StringHelper (not 50% similar)
# This rename adds enough new content to push it below the 50% threshold
mkdir -p src/main/java/io/example/helpers
cat > src/main/java/io/example/helpers/TextUtilities.java <<'EOF'
package io.example.helpers;

/**
 * Comprehensive text manipulation utilities.
 * Provides case conversion, trimming, validation, and formatting.
 */
public class TextUtilities {
    public static String toUpperCase(String input) {
        if (input == null) {
            return null;
        }
        return input.toUpperCase();
    }

    public static String toLowerCase(String input) {
        if (input == null) {
            return null;
        }
        return input.toLowerCase();
    }

    public static String trim(String input) {
        return input == null ? null : input.trim();
    }

    public static boolean isBlank(String input) {
        return input == null || input.trim().isEmpty();
    }

    public static String capitalize(String input) {
        if (isBlank(input)) {
            return input;
        }
        return input.substring(0, 1).toUpperCase() + input.substring(1).toLowerCase();
    }
}
EOF

git rm src/main/java/io/example/util/StringHelper.java
git add src/main/java/io/example/helpers/TextUtilities.java
make_commit "Replace StringHelper with enhanced TextUtilities" "2026-01-06T10:00:00Z"

# Delete: Remove the design doc that exists in the base
git rm docs/archive/OLD_DESIGN.md
make_commit "Remove deprecated design doc" "2026-01-06T11:00:00Z"

# Binary file: Add a small binary
mkdir -p src/main/resources
printf '\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01\x08\x06\x00\x00\x00\x1f\x15\xc4\x89' > src/main/resources/logo.png
git add src/main/resources/logo.png
make_commit "Add binary logo" "2026-01-08T10:00:00Z"

# File with no newline at end
printf 'README for the project' > README.txt
git add README.txt
make_commit "Add README without trailing newline" "2026-01-09T10:00:00Z"

# Mode change: Create a script and make it executable
mkdir -p scripts
cat > scripts/build.sh <<'EOF'
#!/usr/bin/env bash
# Build script
echo "Building..."
EOF
chmod +x scripts/build.sh
git add scripts/build.sh
make_commit "Add executable build script" "2026-01-09T11:00:00Z"

PR101_HEAD=$(git rev-parse HEAD)

# --- PR 102: stacked on PR 101 ---

git checkout -q -b pr102-branch pr101-branch

# Add another class
cat > src/main/java/io/example/core/Division.java <<'EOF'
package io.example.core;

public class Division {
    public double divide(double a, double b) {
        if (b == 0) {
            throw new IllegalArgumentException("Cannot divide by zero");
        }
        return a / b;
    }
}
EOF

git add src/main/java/io/example/core/Division.java
make_commit "Add Division class" "2026-01-10T10:00:00Z"

PR102_HEAD=$(git rev-parse HEAD)

# --- Re-review head: PR 101 + 1 more commit ---

git checkout -q pr101-branch

# Add a small improvement
cat > src/main/java/io/example/core/Calculator.java <<'EOF'
package io.example.core;

public class Calculator {
    public int add(int a, int b) {
        return a + b;
    }

    public int subtract(int a, int b) {
        return a - b;
    }

    public int multiply(int a, int b) {
        return a * b;
    }

    public int divide(int a, int b) {
        if (b == 0) {
            throw new IllegalArgumentException("Cannot divide by zero");
        }
        return a / b;
    }
}
EOF

git add src/main/java/io/example/core/Calculator.java
make_commit "Add divide method with zero check" "2026-01-11T10:00:00Z"

PR101_REREVIEW=$(git rev-parse HEAD)

# --- Rebase-only head: PR 101 rebased onto MASTER_4 ---

git checkout -q master
git checkout -q -b pr101-rebased "$MASTER_4"

# Cherry-pick all PR101 commits onto the new base
# We need to replay the commits with the same timestamps
git cherry-pick "$PR101_BASE".."$PR101_HEAD" >/dev/null 2>&1

PR101_REBASED=$(git rev-parse HEAD)

# --- Create GitHub-style refs ---

git checkout -q master
git update-ref refs/pull/101/head "$PR101_HEAD"
git update-ref refs/pull/102/head "$PR102_HEAD"

# --- Calculate merge-bases ---

MERGE_BASE_101=$(git merge-base "$PR101_HEAD" master)
MERGE_BASE_102=$(git merge-base "$PR102_HEAD" master)

# --- Write manifest.json ---

cat > manifest.json <<EOF
{
  "master": "$MASTER_4",
  "master.1": "$MASTER_1",
  "master.2": "$MASTER_2",
  "master.3": "$MASTER_3",
  "master.4": "$MASTER_4",
  "pr101.base": "$PR101_BASE",
  "pr101.head": "$PR101_HEAD",
  "pr101.rereview": "$PR101_REREVIEW",
  "pr101.rebased": "$PR101_REBASED",
  "pr101.merge_base": "$MERGE_BASE_101",
  "pr102.base": "$PR101_HEAD",
  "pr102.head": "$PR102_HEAD",
  "pr102.merge_base": "$MERGE_BASE_102"
}
EOF

echo "Repository created successfully in $TARGET"
echo "Manifest written to $TARGET/manifest.json"
