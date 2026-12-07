---
id: FIX-1
milestone: M1
depends: [GIT-2]
module: git
owns:
  - "modules/git/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/process/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/ProcessRunnerContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/ScriptedProcessRunner.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/git/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryGit.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/GitContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/RepoSpec.java"
  - "modules/cli/src/*/java/dev/joao/skeptic/cli/internal/JdkProcessRunner*.java"
  - "modules/cli/src/test/**"
  - "fixtures/git/**"
sec: true
status: ready
---

**Goal:** fix the confirmed findings of the Fable review of wave 2a in `git` (diffs, line mapping, grep) and the process-output cap they depend on.

**Read:** `docs/reviews/wave2a-review-fable.md` (sections GIT-2, X2, X3, and MCP-1 M1 and M2 for the git side), `docs/wp/GIT-2.md`, `modules/git/README.md`, `modules/cli/README.md`, DESIGN §6.1, §9.1, §14, `CLAUDE.md`.

**Coordinator grants:** you may change `core.process` (`ProcessSpec`, `ProcessResult`) and `cli`'s `JdkProcessRunner` additively for the output cap. Keep every existing caller compiling, update `ProcessRunnerContract` and `ScriptedProcessRunner`.

**Deliver (each with a test that fails before the fix):**

- G1, G3: decode git's C-quoted paths fully (octal escapes as UTF-8 bytes, `\t`, `\n`, `\"`, `\\`). Prefer `-z` output where git offers it.
- G4: never split paths from the `diff --git` header when `---`/`+++` or `rename from/to` lines give them. Paths with ` b/` inside work.
- G2: `RealLineMapper` catches only "commits share no history" (a specific exception from `RealDiffSource`). Parse errors and timeouts propagate.
- G5: real goldens in `src/test/resources/diff/`: non-ASCII, tab, quote, ` b/` directory, renamed non-ASCII file, deleted file, binary. Assert whole `FileDiff`s.
- G6: property tests assert the expected unchanged lines are present (compute with `LineDiff`), include insertions, print the seed.
- G7: binary files map to empty. Cache `PrDiff` per (from, to) in the mapper.
- X2: `ProcessSpec.maxOutputBytes` (default 64 MiB). Past it the runner stops reading, terminates the tree and returns a result flagged `truncated` (or throws a typed exception, your choice, documented). Tests in the contract.
- MCP-1 M1 and M2 git side: `grep` passes `--max-count` and stops after the caller's limit, parses `-z`/`--null` output so `:` and non-ASCII in file names work. `GitObjects` gets a blob size lookup (`cat-file --batch-check`) so callers can refuse big blobs before reading. Add both to `GitContract` and `InMemoryGit` (coordinator grant: `core.git` additive changes and the two test fixtures).
- X3: decide with evidence whether deleted files should carry their removed lines as a hunk, implement it consistently in `UnifiedDiffParser` and `InMemoryGit`, and note it in the README.

**Out of scope:** callers in `mcp` and `workflows` (FIX-3, FIX-2 use your new APIs).

**Checks:** `CI=true ./gradlew :core:check :cli:check :git:check`, `bin/check`, `bin/check-ownership FIX-1`.
