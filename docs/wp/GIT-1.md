---
id: GIT-1
milestone: M1
depends: [FND-4]
module: git
owns:
  - "modules/git/**"
sec: true
status: ready
---

**Goal:** Skeptic's git layer for objects, refs and clones: a `GitObjects` implementation over `git cat-file --batch`, fetch with explicit refspecs into the main clone, and per-job `--shared` clones that hold exactly the pinned refs and none of the repo's agent configuration.

**Read:** DESIGN §6.1 (steps 1, 2 and 4), §9.1, §14, §15, IMPLEMENTATION §2-5 and §8, `modules/git/README.md`, `fixtures/git/make-repo.sh` and `fixtures/git/expected-manifest.json`, `CLAUDE.md`.

**Consumes (do not edit):** `core.git` (`GitObjects`, `GrepMatch`, `LogEntry`, `BlameLine`), `core.model` (`CommitSha`, `RepoPath`, `LineRange`, `PrNumber`), `core.process` (`ProcessRunner`, `ProcessSpec`), `GitContract`, `RepoSpec`.

**Fakes:** `InMemoryGit` for reference behaviour. Tests run the real `git` binary against temporary repos built from `RepoSpec` or `fixtures/git/make-repo.sh`. Depend on `testImplementation(project(":cli"))` for a real `JdkProcessRunner` in tests. Main code takes a `ProcessRunner` and never constructs processes itself.

**Deliver:**

- `GitObjects` over a long-lived `git cat-file --batch` process per repo (blob, resolve), plus `merge-base`, `merge-base --is-ancestor`, `ls-tree` with glob semantics as `GitContract` defines, `grep`, `log` and `blame`. Every git call passes argv only, sets `GIT_CONFIG_GLOBAL=/dev/null`, `GIT_CONFIG_NOSYSTEM=1`, `GIT_TERMINAL_PROMPT=0`, and never expands user input into options (`--` before paths, refs validated).
- `MainClone`: create or open `~/.skeptic/repo` (path injected), fetch `master`, `refs/pull/<N>/head`, stack parents and a previous head with explicit refspecs, return pinned SHAs.
- `JobClone`: `git clone --shared --no-checkout` from the main clone into a given directory, then `refs/review/<N>` at the pinned head and `refs/remotes/origin/<base>` at the pinned base, `origin` URL set to the GitHub URL, checkout of the head, then delete `.claude/` and `.mcp.json` from the working tree. Hooks disabled (`core.hooksPath=/dev/null`).
- A `GitModule` or factory as the public entry point.

**Acceptance:**

- `RealGitObjectsTest extends GitContract` with `supportsDiffs()` returning `false` (diffs and line mapping are GIT-2). All other contract tests pass.
- A job clone has exactly the pinned refs (`git for-each-ref` lists only them plus `HEAD`), the head checked out, `origin` set to the given URL, and no `.claude/` or `.mcp.json` even when the source commit has them.
- Hostile inputs are refused or treated as data: refs starting with `-`, paths starting with `-`, globs with `..`, refnames with spaces or `:`.
- The `cat-file` process is closed on `close()` and restarted if it dies. No test needs the network.

**Out of scope:** `DiffSource`, `LineMapper` and index checkouts (GIT-2, IDX-1). Recording `gh` calls (AI-1, WF-1).

**Checks:** `CI=true ./gradlew :git:check`, `bin/check`, `bin/check-ownership GIT-1`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
