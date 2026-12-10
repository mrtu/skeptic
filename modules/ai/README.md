# ai

Replay recorder and shims, run directory, settings, addendum, stream parser, assertions, runner, canaries.

- **Public API:** `dev.joao.skeptic.ai`. Everything under `dev.joao.skeptic.ai.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :ai:check`
- **Skill tests:** `CI=true ./gradlew :ai:skillTest`

## Packages

### `stream`

Parses `claude --output-format stream-json` traces into typed events (AI-3).

- **Streaming:** reads from `InputStream`, tracking byte offsets correctly for multi-byte UTF-8 and CRLF. Blank lines are skipped in a loop. A line over 32 MiB is skipped to its end and reported with a 4 KiB excerpt, never held.
- **Never throws:** emits `ParseProblemEvent` for bad JSON, truncated or overlong lines. Odd-shaped values (an object where a string is expected) don't make a valid line a problem.
- **Events:** `SystemInitEvent` (tools, skills, MCP servers), `AssistantMessageEvent` (text, tool_use, and `OtherBlock` for thinking or any later block), `UserMessageEvent` (array `tool_result` content joined), `ResultEvent` (cost, usage, denials), `UnknownEvent`, `ParseProblemEvent`.
- **Start-up assertions:** pure function over `StartupAssertions.Expected`. The built-in tools must be exactly `Invocations.TOOLS`, no MCP server other than `skeptic` may appear, no other server's tool, and with an exact set no extra `mcp__skeptic__*` tool. Then skill, model and permission mode. Each failure has a reason code.
- **Trace writer:** appends raw bytes, indexes a line only after it is written, and takes each offset from the file's size. The index is in memory: the caller persists it.
- **Fixtures:** `fixtures/stream-json/` has 7 real traces (6 from AI-3 without `skeptic`, one connected to APP-5's `/mcp`), plus a manifest for parameterised tests.

### `replay`

Records `gh` and `linear` CLI calls during sync and replays them offline inside the sandbox (AI-1).

- **Recording:** `Recorder` (public, in `ai.replay`) takes a `ProcessRunner`, the real CLI's absolute path, the replay directory and a `Clock` by constructor. It validates calls against an allow list (mirrored from `cli` module), executes allowed read-only calls via the runner, and writes argv, stdout, stderr and exit code to `control/replay/{gh,linear}.jsonl`. 
  - **No main in ai module:** the recorder process main lives in `app` (it may use the system clock) and calls `RecorderLauncher.run(args, clock)` in `workflows` (WF-1).
  - **Stdin support:** Passed through `ProcessSpec.stdin(bytes)`. Read from the recorder's own stdin only when it's not a TTY or `/dev/null`, hashed into the key per the format.
- **Records:** `ReplayRecords.append` assigns `dupIndex` under a file lock. `ReplayRecord` and `RecordBody` are public, for WF-1. Text bodies exclude control bytes other than tab, CR and LF, so the shim's awk decoder never meets NUL.
- **Replay:** shims in `control/bin/{gh,linear}`, POSIX sh syntax under `#!/bin/bash -p` (bash for the canary's `/dev/tcp`, `-p` so the agent's `BASH_ENV` is never read), compute a SHA-256 key from argv, find the record with a string-aware awk reader, and reproduce stdout, stderr and the exit code byte for byte. The shim must live at `<run>/control/bin/<cli>`: it finds the run directory from its own path, never from the environment, and pins `PATH=/usr/bin:/bin`. The duplicate counter lives in `work/tmp/replay-state/`, because each call is a new process. A call past its last recorded duplicate replays that one and is logged to `work/tmp/replay-repeats.jsonl`. No network, no writes outside `work/tmp`.
- **Allow list:** refuses mutations, `--hostname`, `@`-prefixed file indirection, non-GET HTTP methods, and GraphQL mutations/subscriptions. Kept in sync with `cli` module via shared test fixture `contracts/replay-cases.json`.
- **Security:** argv treated as pure data. Hostile arguments (command substitution, globs, etc.) are hashed, never executed.

### `rundir`

Builds the run directory structure for offline AI review jobs (AI-2).

- **Structure:** per DESIGN §7.2: `control/` (settings, mcp.json, shims, replay data), `config/` (skill copy), `work/` (writable: review files, tmp), `repo/` (per-job clone).
- **Settings:** schema-validated JSON with sandbox rules, permissions and feature flags.
- **Skill copy:** byte-for-byte copy with SHA-256 hash recorded. Symlinks cause the build to fail (security).
- **Addendum:** system prompt extension with facts summary, MCP tool list, project CLAUDE.md from merge-base, and writing style. Two sections more when the run spec carries them:
  - **`## Since the last review`** (FIX-24, FIX-27, `RunSpec.since`): the previous and the new head and base, the rebase check's verdict, then three lists, each in one fenced block of at most 1,600 characters with the count of the rest: the commits since the previous head (oldest first), the files changed (change, `+added -deleted`, path) and the prior findings with their primary anchor's state (`UNCHANGED`, `CODE_CHANGED`, `MOVED`, `LOST`, `NO_ANCHOR`). Every quoted item is cleaned and cut at 200 characters, and the section says the subjects, authors, paths and titles are data. A list cut at 50 commits or 200 files says so. A list git could not read says "Not read" in Skeptic's fixed words, never "None." (UX2-3).
  - **`## Context from the user for this review`** (UX §3.5, `RunSpec.context`): the REVIEW job's `params.context`, at most 2,000 characters, after UX §3.5's framing word for word, in a fence longer than any backtick run in it.
- **Public API:** `RunDirectories.builder(settingsSchema, mcpTools, writingStyle)` returns a `RunDirectoryBuilder`.

### `runner` (AI-4)

- `ClaudeRunner.start(RunRequest, RunListener)` launches `claude` with the argv and env of DESIGN §7.3 (`Invocations`, goldens in `src/test/resources/runner/`), installs the `gh` and `linear` replay shims into `control/bin`, streams `trace.jsonl` with its index, and returns a `RunHandle` (cancel, await, pid).
- Start-up assertions on `system/init`, plus the skill expansion read from the session transcript (`ExpansionCheck`, positional: see DESIGN §7.6). `NOT_A_PR` fires only when the first line of the preamble fence is `not-a-pr` or starts `not-a-pr: `, with the reason cleaned and cut to 200 characters. A failure kills the process group. A run with no `system/init` aborts with `NO_SYSTEM_INIT`, and a required expansion that was never verified with `SKILL_EXPANSION_UNVERIFIED`, whatever the result says.
- Process group: `claude` starts under a `/usr/bin/perl` wrapper (`ProcessGroups`) that calls `setsid`, refuses a command that is not an executable file (`LAUNCH_FAILED`), double-forks a watchdog into the group and `exec`s `claude` with stdin on `/dev/null`. The watchdog reads a pipe whose write end only the JVM holds (`openStdin`) and SIGKILLs the group at end of file, so `claude` dies with the JVM even on SIGKILL or a crash. Stops send SIGTERM then SIGKILL to the group. A decision taken before the process handle is stored is applied right after.
- Leftovers (`Leftovers`): while `claude` runs, every 500 ms sample records each descendant and its process group. When `claude` exits, its group, every recorded group whose id was not reused, every descendant seen, and then every process whose working directory (`lsof`) or arguments (`ps`) name the run root are killed, in rounds until none is left, before anything else. The JVM, its ancestors and its other children are never touched, nor is a process with an ancestor older than `claude` (the user's terminal in the run root, say). The environment is not used: macOS hides it for Apple's and hardened binaries. Residual: a process that leaves the group and the run root, names neither, and was never sampled as a group leader.
- Budget: `--max-budget-usd` plus a streamed cost estimate. Cancel kills the group. Resume reuses the flags with `--resume`. A stdout line over 32 MiB fails the run (`STREAM_LINE_TOO_LONG`).
- Deadlines (expansion timeout, maximum duration) are measured on a monotonic source (`System.nanoTime()` by default), which does not advance while the Mac sleeps: a review suspended by sleep spent nothing, so it keeps its time. Tests pass their own source to `ClaudeRunner`. Canary hits are dated by the `Clock`.
- Sleep and network loss (JOB-2): a failed call (`CLAUDE_ERROR`, `NO_RESULT`) or one that wrote nothing for `RunnerOptions.stallTimeout` of run time (30 min, monotonic, `STALLED`) ends `RunStatus.INTERRUPTED`, resumable, never `FAILED`: `PAUSED_BY_SLEEP` when the Mac slept in the silence that led to it (between the line before the result and the result, or since the last line), seen as a wall-clock delta more than `sleepThreshold` (30 s) beyond the monotonic delta, else `NETWORK_LOST` when the result text or the stderr tail names a lost connection or a failed lookup (`Connection error`, `ECONNRESET`, `ENOTFOUND`, `getaddrinfo`, `fetch failed`...), or it stalled. A sleep followed by more output is not blamed. Its cost is the call's as reported, so the resume (`priorSessionCostUsd`) charges the session once. A long sleep alone never stops a call that goes on after the wake.
- Canary: a loopback listener per run. Any connection, at any time, aborts the run with `SANDBOX_INACTIVE`.
- When `claude` ends, its leftovers are killed, then the review files are copied into `control/review-snapshot` with SHA-256 (`RunOutcome.reviewSnapshot`). `work` is opened once and checked against its file key, `review` is opened relative to it with `O_NOFOLLOW`, and each file is read relative to `review` through one `O_NOFOLLOW` channel, so a directory or file swapped for a link is refused (`*` when the directory itself is). Entries that are not copied (too large, a link, not a regular file) are in `RunOutcome.skippedReviews`. Later steps read the copy only.
- `ClaudeRunner.close()` stops every live run (`CANCELLED`, `RUNNER_CLOSED`) and refuses new ones. The app calls it on shutdown.

### `canary` (AI-4)

- `PreflightCanary` first runs a positive control: the run's `gh` shim and a scratch copy of `canary.sh` (`#!/bin/bash`, for `/dev/tcp`), unsandboxed, must each reach a listener of Skeptic's own, or the pre-flight fails without calling `claude`. Then it runs `control/bin/canary` with the same flags and a cheap model, checks the outcomes from Skeptic's side, and stores the verdict per (CLI version, `CliIdentity.preflightKey()`): a hash of the settings template, the canary script, the replay shim and the argv and environment skeleton. `PreflightLedgerGate` refuses AI runs until it passes.
