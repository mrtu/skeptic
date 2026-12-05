# workflows

Job handlers that combine modules: sync, review, export, index, analyse, overlay-apply. PR snapshot store.

- **Public API:** `dev.joao.skeptic.workflows`. Everything under `dev.joao.skeptic.workflows.internal` is private to this module.
- **May depend on:** core, cli, git, store, reviewfile, findings, index, graph, analyse, overlay, ai, mcp, jobs.
- **Factories:** `WorkflowsModule.SCHEMA` (order 20, after jobs) and `WorkflowsModule.prSnapshots(dataSource)`.
- **Test:** `CI=true ./gradlew :workflows:check`

## Sync (WF-1)

- **Handler:** `sync.SyncHandler`, stages `refs`, `job-clone`, `recording`, `snapshot`, `diff`, `facts` (DESIGN §6.1). Each stage checks `JobContext.isCancelled()` first. A clone or replay data left by an interrupted attempt is deleted before the stage runs again.
- **Recording:** `pr_context.sh <N> --no-fetch --markdown`, `rebase_check.sh` on a re-review, then `pr_context.sh <N> --no-fetch --json --linear`, run from the user's skill scripts in the job clone. The recorder executables live in `<run>/sync/bin`, not `control/bin` (which holds the review run's replay shims), and are deleted when recording ends, so a review run cannot reach the real CLIs. Replay data goes to `<run>/control/replay` per `contracts/replay-format.md`.
- **Cancellation and limits:** scripts run through `ProcessRunner.start`, polled every 100 ms. Cancel terminates the whole process tree and throws `CancellationException`. Output past 16 MiB per stream is discarded and fails the stage. Nothing is saved for a failed or cancelled stage.
- **Recorder entry point:** `sync.RecorderLauncher.run(args, clock, runner, in, out, err)`. The `main` lives in `app` (`dev.joao.skeptic.app.RecorderMain`), which owns the system clock. `SyncSettings` names the java executable, classpath and main class used by the generated wrappers.
- **Snapshot:** `internal.sync.SnapshotParser` reads the skill's snake_case JSON (`base_ref`, `review_threads`, `ci[].conclusion`, `stack.down[].number`, `linear_ids`). Threads carry only the first comment's snippet and no id, so ids are positional (`thread-1`, ...) and the comment time is the sync time. The PR body is not in the skill's JSON and is stored empty.
- **Tests:** `SyncIntegrationTest` (tag `skill`) syncs the fixture repo against a fake `gh` serving `fixtures/gh/pr101`, then replays `pr_context.sh 101 --markdown` through AI-1's shim and compares byte for byte. `SyncCancellationTest` cancels during recording with a fake skill script.
