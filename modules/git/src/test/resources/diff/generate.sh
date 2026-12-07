#!/bin/sh
# Regenerates the diff goldens in this directory from a throwaway repository, with the same flags as
# RealDiffSource. Usage: sh generate.sh (from any directory). Needs only git.
set -eu
out=$(cd "$(dirname "$0")" && pwd)
repo=$(mktemp -d)
trap 'rm -rf "$repo"' EXIT
cd "$repo"
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_DATE=2026-01-01T10:00:00Z GIT_COMMITTER_DATE=2026-01-01T10:00:00Z
git init -q --initial-branch=master
git config user.name Test
git config user.email test@example.com

tab=$(printf 't\tab.txt')
printf 'one\ntwo\n' > café.txt
printf 'quoted\n' > 'q"t.txt'
printf 'tabbed\n' > "$tab"
mkdir -p 'x b' 'y b'
printf 'spaced\n' > 'x b/c.txt'
printf '#!/bin/sh\n' > 'y b/run.sh'
printf 'r1\nr2\nr3\nr4\nr5\n' > résumé.md
printf 'gone 1\ngone 2\ngone 3\n' > deleted.txt
printf 'PNG\000one' > image.png
printf 'PNG\000one' > 'x b/pic.png'
git add -A
git commit -q -m base

printf 'one\ntwo changed\n' > café.txt
printf 'quoted changed\n' > 'q"t.txt'
printf 'tabbed changed\n' > "$tab"
printf 'spaced changed\n' > 'x b/c.txt'
chmod +x 'y b/run.sh'
git mv résumé.md naïve.md
printf 'r1\nr2\nr3\nr4\nr5 edited\n' > naïve.md
git rm -q deleted.txt
printf 'PNG\000two' > image.png
printf 'PNG\000two' > 'x b/pic.png'
: > 'x b/empty.txt'
git add -A
git commit -q -m head

diff() {
    git diff --no-color --no-ext-diff --no-textconv -M --full-index --src-prefix=a/ --dst-prefix=b/ HEAD~1 HEAD -- "$@"
}
diff café.txt > "$out/non-ascii.diff"
diff "$tab" > "$out/tab.diff"
diff 'q"t.txt' > "$out/quote.diff"
diff 'x b/c.txt' > "$out/b-directory.diff"
diff 'y b/run.sh' > "$out/b-directory-mode.diff"
diff 'x b/empty.txt' > "$out/b-directory-empty.diff"
diff résumé.md naïve.md > "$out/rename-non-ascii.diff"
diff deleted.txt > "$out/deleted.diff"
diff image.png > "$out/binary.diff"
diff 'x b/pic.png' > "$out/b-directory-binary.diff"
diff > "$out/all.diff"
