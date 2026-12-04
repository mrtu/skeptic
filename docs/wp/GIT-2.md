---
id: GIT-2
milestone: M2
depends: [GIT-1]
module: git
owns:
  - "modules/git/src/*/java/dev/joao/skeptic/git/diff/**"
  - "modules/git/src/*/java/dev/joao/skeptic/git/mapping/**"
  - "modules/git/src/*/java/dev/joao/skeptic/git/internal/diff/**"
  - "modules/git/src/*/java/dev/joao/skeptic/git/internal/mapping/**"
  - "modules/git/src/test/resources/diff/**"
  - "modules/git/src/test/java/dev/joao/skeptic/git/internal/RealGitObjectsTest.java"
  - "modules/git/src/main/java/dev/joao/skeptic/git/GitModule.java"
  - "modules/git/README.md"
sec: false
status: ready
---

**Goal:** the PR diff and line mapping over real git: `DiffSource` gives the three-dot diff as files and hunks, and `LineMapper` moves a line range from one commit to another.

**Read:** DESIGN §6.3, §9.1, §11.2, §15, IMPLEMENTATION §2-5 and §8, `modules/git/README.md`, GIT-1's code (`RealGitObjects`, `GitEnv`, `CatFileBatch`, the security tests), `core.git` (`DiffSource`, `PrDiff`, `FileDiff`, `Hunk`, `DiffLine`, `ChangeType`, `LineMapper`), `GitContract`, `InMemoryGit` and `LineDiff` in `core` test fixtures, `CLAUDE.md`.

**Consumes (do not edit):** `core.git`, `core.process`, `GitContract`, `RepoSpec`. GIT-1's `GitEnv` (every git call uses `.env(GitEnv.secure()).cleanEnvironment()`).

**Fakes:** `RepoBuilder` (GIT-1) for real repositories in temp dirs. `InMemoryGit` as the reference behaviour.

**Deliver:**

- `DiffSource` over `git diff --no-color --no-ext-diff --no-textconv -M --full-index base...head` (three-dot), with a unified diff parser into `FileDiff` and `Hunk`. Renames and copies, binary files, deletions and additions, mode changes, `\ No newline at end of file`, paths with spaces, quotes and non-ASCII (handle git's C-quoted paths, or use `-z` forms where they exist).
- `LineMapper` from the hunks between two commits, matching `InMemoryGit` semantics: unchanged lines move, changed or deleted lines report as unmappable or nearest, per the `core` contract.
- Wire both into `GitModule` and remove the stubs and `supportsDiffs() = false` from `RealGitObjectsTest`, so the whole `GitContract` runs against real git.
- No argument from a PR (path, ref) may be read as an option: validate SHAs, put paths after `--`.

**Acceptance:**

- `RealGitObjectsTest extends GitContract` with every test running, none skipped.
- Golden tests from real repositories: renames with edits, binary, no newline at end of file, mode change, a path with spaces and a C-quoted path.
- Property tests for mapping: for random edits made with `RepoBuilder`, mapping an unchanged line lands on the same text, and mapping is the identity when nothing changed.

**Out of scope:** blame, the UI, symbol-aware mapping.

**Checks:** `CI=true ./gradlew :git:check`, `bin/check`, `bin/check-ownership GIT-2`.

**Report:** what was built, deviations, contract change requests, follow-ups.
