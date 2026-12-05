# ai

Replay recorder and shims, run directory, settings, addendum, stream parser, assertions, runner, canaries.

- **Public API:** `dev.joao.skeptic.ai`. Everything under `dev.joao.skeptic.ai.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :ai:check`
- **Skill tests:** `CI=true ./gradlew :ai:skillTest`

## Packages

### `stream`

Parses `claude --output-format stream-json` traces into typed events (AI-3).

- **Streaming:** reads from `InputStream`, tracking byte offsets correctly for multi-byte UTF-8 and CRLF.
- **Never throws:** emits `ParseProblemEvent` for bad JSON, truncated lines, unknown events. No exceptions.
- **Events:** `SystemInitEvent` (tools, skills, MCP servers), `AssistantMessageEvent`, `UserMessageEvent`, `ResultEvent` (cost, usage, denials), `UnknownEvent`, `ParseProblemEvent`.
- **Start-up assertions:** pure function checking MCP server connected with expected tools, skill loaded, model, permission mode. Each failure has a reason code.
- **Trace writer:** appends lines with byte offset index for UI seeking.
- **Fixtures:** `fixtures/stream-json/` has 6 real traces captured with isolated settings (no personal MCP servers), plus a manifest for parameterised tests.

### `replay`

Records `gh` and `linear` CLI calls during sync and replays them offline inside the sandbox (AI-1).

- **Recording:** `Recorder` (public, in `ai.replay`) takes a `ProcessRunner`, the real CLI's absolute path, the replay directory and a `Clock` by constructor. It validates calls against an allow list (mirrored from `cli` module), executes allowed read-only calls via the runner, and writes argv, stdout, stderr and exit code to `control/replay/{gh,linear}.jsonl`. 
  - **No main in ai module:** the recorder process main lives in `app` (it may use the system clock) and calls `RecorderLauncher.run(args, clock)` in `workflows` (WF-1).
  - **Stdin support:** Passed through `ProcessSpec.stdin(bytes)`. Read from the recorder's own stdin only when it's not a TTY or `/dev/null`, hashed into the key per the format.
- **Records:** `ReplayRecords.append` assigns `dupIndex` under a file lock. `ReplayRecord` and `RecordBody` are public, for WF-1. Text bodies exclude control bytes other than tab, CR and LF, so the shim's awk decoder never meets NUL.
- **Replay:** POSIX sh shims in `control/bin/{gh,linear}` compute a SHA-256 key from argv, find the record with a string-aware awk reader, and reproduce stdout, stderr and the exit code byte for byte. The shim must live at `<run>/control/bin/<cli>`: it finds the run directory from its own path, never from the environment, and pins `PATH=/usr/bin:/bin`. The duplicate counter lives in `work/tmp/replay-state/`, because each call is a new process. No network, no writes outside `work/tmp`.
- **Allow list:** refuses mutations, `--hostname`, `@`-prefixed file indirection, non-GET HTTP methods, and GraphQL mutations/subscriptions. Kept in sync with `cli` module via shared test fixture `contracts/replay-cases.json`.
- **Security:** argv treated as pure data. Hostile arguments (command substitution, globs, etc.) are hashed, never executed.

### `rundir`

Builds the run directory structure for offline AI review jobs (AI-2).

- **Structure:** per DESIGN §7.2: `control/` (settings, mcp.json, shims, replay data), `config/` (skill copy), `work/` (writable: review files, tmp), `repo/` (per-job clone).
- **Settings:** schema-validated JSON with sandbox rules, permissions and feature flags.
- **Skill copy:** byte-for-byte copy with SHA-256 hash recorded. Symlinks cause the build to fail (security).
- **Addendum:** system prompt extension with facts summary, MCP tool list, project CLAUDE.md from merge-base, and writing style.
- **Public API:** `RunDirectories.builder(settingsSchema, mcpTools, writingStyle)` returns a `RunDirectoryBuilder`.

### `runner` (AI-4)

- `ClaudeRunner.start(RunRequest, RunListener)` launches `claude` with the argv and env of DESIGN §7.3 (`Invocations`, goldens in `src/test/resources/runner/`), installs the `gh` and `linear` replay shims into `control/bin`, streams `trace.jsonl` with its index, and returns a `RunHandle` (cancel, await, pid).
- Start-up assertions on `system/init`, plus the skill expansion read from the session transcript (`ExpansionCheck`, positional: see DESIGN §7.6). A failure kills the process tree.
- Budget: `--max-budget-usd` plus a streamed cost estimate. Cancel kills the tree. Resume reuses the flags with `--resume`.
- Canary: a loopback listener per run. Any connection aborts the run with `SANDBOX_INACTIVE`.
- When `claude` ends, descendants seen during the run are killed and the review files are copied into `control/review-snapshot` with SHA-256 (`RunOutcome.reviewSnapshot`). Later steps read the copy only.

### `canary` (AI-4)

- `PreflightCanary` runs `control/bin/canary` with the same flags and a cheap model, checks nine outcomes from Skeptic's side, and stores the verdict per (CLI version, settings template hash). `PreflightLedgerGate` refuses AI runs until it passes.
