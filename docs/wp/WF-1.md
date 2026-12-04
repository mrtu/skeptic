---
id: WF-1
milestone: M1
depends: [CLI-1, GIT-1, AI-1, JOB-1, ANA-0]
module: workflows
owns:
  - "modules/workflows/README.md"
  - "modules/workflows/build.gradle.kts"
  - "modules/workflows/src/main/java/dev/joao/skeptic/workflows/package-info.java"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/sync/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/snapshot/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/sync/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/snapshot/**"
  - "modules/workflows/src/main/resources/db/workflows/**"
  - "modules/workflows/src/test/resources/sync/**"
sec: true
status: ready
---

**Goal:** the `sync` job handler (DESIGN §6.1): fetch and pin refs, build the per-job clone, record the skill's preamble `gh` and `linear` calls through AI-1's recorder, save a `PrSnapshot`, compute the diff summary and the tier 1 facts pack.

**Read:** DESIGN §5, §6.1, §6.7, §7.2, §12, §14, §15, IMPLEMENTATION §2-5 and §8, `contracts/replay-format.md`, `modules/workflows/README.md`, and the READMEs and public APIs of `jobs` (`JobHandler`, `JobContext`, `StageResult`), `git` (`MainClone`, `JobClone`, `GitModule`), `ai` (`replay` and `rundir`, `recorder-template.sh`), `cli` (`GitHubCli`, `ProcessRunners`), `analyse` (`facts`), `store`. Read `~/.claude-optz/skills/code-review/scripts/pr_context.sh` and `rebase_check.sh` in place to see their arguments. Never copy them. `CLAUDE.md`.

**Consumes (do not edit):** `core.pr` (`PrSnapshots`, `PrSnapshot`, `PrContext`), `core.git` (`DiffSource`, `GitObjects`), `core.facts`, `core.job`, the public APIs above. `DiffSource` over real git is GIT-2, in progress: code against the port and use `InMemoryGit` or `RepoBuilder` in tests.

**Fakes:** `ScriptedProcessRunner`, `InMemoryGit`, `InMemoryPrSnapshots` (reference for your SQLite `PrSnapshots`), `PrSnapshotsContract`, `RecordingJobEvents`, `MutableClock`, `TestDatabase`. `fixtures/gh` and `fixtures/git/make-repo.sh` for the integration test.

**Deliver:**

- **SQLite `PrSnapshots`** under `db/workflows`, passing `PrSnapshotsContract`.
- **Recorder launcher:** the Java entry point behind `recorder-template.sh` that wires `ProcessRunners.jdk()` into AI-1's `Recorder` (AI-1 left this to WF-1). Generate `gh` and `linear` recorder executables into a sync-only bin directory with the real CLIs' absolute paths injected. The recorder must not be reachable from the review run's PATH.
- **Sync handler** (`JobHandler`), with stages reported through `JobContext`: refs (`MainClone.fetch`, pinned head and base tip), job clone (`JobClone.create`), recording (`pr_context.sh <N> --markdown` and, on re-reviews, `rebase_check.sh` with its expected arguments, run from the user's original skill scripts in the job clone with the recorder first on PATH), Skeptic's own snapshot (`pr_context.sh <N> --json --linear` through the recorder too), save `PrSnapshot`, diff summary, facts pack tier 1 via `analyse.facts`, saved per (PR, head).
- Replay data written where AI-2's run directory builder expects it, per `contracts/replay-format.md`.
- Cancellation honoured between stages and during long processes. A failed stage leaves no half-written snapshot.

**Acceptance:**

- `SqlitePrSnapshotsTest extends PrSnapshotsContract` passes.
- An integration test on the fixture repo with a fake `gh` serving `fixtures/gh/pr101`: after sync, the snapshot, the replay JSONL (non-empty, no refused reads) and the facts pack exist, and replaying `pr_context.sh 101 --markdown` through AI-1's shim gives the recorded output. Tag it `skill` if it needs the real skill scripts.
- A write call attempted during recording is refused and never reaches the fake `gh`.
- Cancel during recording stops the process and leaves no snapshot.

**Out of scope:** the review handler (WF-2), the real `DiffSource` (GIT-2), Linear beyond what `pr_context.sh --linear` records.

**Checks:** `CI=true ./gradlew :workflows:check`, `CI=true ./gradlew :workflows:skillTest`, `bin/check`, `bin/check-ownership WF-1`.

**Report:** what was built, deviations, contract change requests, follow-ups.
