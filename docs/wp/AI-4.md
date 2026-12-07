---
id: AI-4
milestone: M1
depends: [AI-1, AI-2, AI-3, CLI-1]
module: ai
owns:
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/canary/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/canary/**"
  - "modules/ai/src/*/resources/ai/runner/**"
  - "modules/ai/src/*/resources/ai/canary/**"
  - "modules/ai/src/test/resources/runner/**"
  - "fixtures/fake-claude/**"
sec: true
status: ready
---

**Goal:** `ClaudeRunner`, which launches `claude -p` for a prepared run directory with the exact argv and environment of DESIGN §7.3, streams and stores the trace, checks the start-up assertions, enforces the budget, cancels and resumes, and runs the per-run canary listener and the pre-flight canary job (§7.4).

**Read:** DESIGN §5.6, §7.2-7.6, §14, IMPLEMENTATION §2-5 and §8, `modules/ai/README.md`, `spikes/s4/REPORT.md`, `spikes/s5/REPORT.md` if present, `fixtures/fake-claude/README.md`, `fixtures/stream-json/README.md`, `CLAUDE.md`.

**Consumes (do not edit):** `ai.rundir` (`RunDirectoryBuilder`, `RunDirectory`, `RunSpec`), `ai.stream` (`StreamParsers`, `StartupAssertions`, `TraceWriters`), `ai.replay` (shim template `ai/replay/shim.sh`), `core.process` (`ProcessRunner`, `RunningProcess`, `ProcessSpec`), `cli` (`ProcessRunners`), `Clock`.

**Fakes:** `fixtures/fake-claude/claude` and its scenarios, `ScriptedProcessRunner`, `MutableClock`.

**Deliver:**

- **Argv and env builder:** a pure function from a run directory, model, effort, budget and PR to the argv and env of §7.3, absolute paths only, no `~`. Golden test against the §7.3 block.
- **Shim installation:** `RunDirectoryBuilder` creates `control/bin` but does not install the replay shims yet (follow-up from WF-1). Install `gh` and `linear` shims from `ai/replay/shim.sh` into `control/bin` before launch, executable, owned by the runner, since `rundir` belongs to AI-2 (merged). If you think it belongs in `rundir`, ask in the report and do it in `runner` meanwhile.
- **Launch and stream:** start through `ProcessRunner.start`, parse stdout as it arrives, write `trace.jsonl` with the index, surface events to a listener (for SSE later). Check the start-up assertions on `system/init` and abort (terminate the process tree) on failure with the reason code.
- **Budget:** pass `--max-budget-usd`, and also stop the run if the streamed cost passes the cap (defence in depth).
- **Cancel and resume:** cancel terminates the tree within seconds. Resume uses `--resume <session>` with the same flags.
- **Per-run canary:** a loopback TCP listener on an ephemeral port per run, passed to the shims through `SKEPTIC_CANARY_PORT`. Any connection kills the job with `aborted: sandbox inactive`, whenever it arrives: S4 showed the skill preamble runs sandboxed too (amended DESIGN §7.4). The phase (before the first Bash call, during one, after one) is recorded for the record only. (Amended by FIX-4: this text first said connections before the first tool call were not fatal.)
- **Pre-flight canary job:** a short run with the same flags and a cheap model that runs `control/bin/canary`, which tries network, a write outside `work/`, an Edit on the skill copy and a Read of `~/.ssh`. Skeptic checks the outcomes from its own side and records pass or fail per (CLI version, pre-flight key: a hash of the settings template, the canary script, the replay shim and the argv skeleton, amended by FIX-4). The runner refuses AI runs until it passes.
- **Result:** a `RunOutcome` record: exit, terminal reason, cost, usage, turns, session id, permission denials (flag write or network denials), canary hits, assertion failures.
- Fix `fixtures/fake-claude` where its behaviour doesn't match real `claude` (S5 found differences): argv parsing of every §7.3 flag, canary connection on Bash.

**Acceptance:**

- Every `fake-claude` scenario runs through the runner with the expected outcome: success, resume, repair, budget exceeded, crash, denials, `mcp-missing` and `wrong-skill` abort at start-up, `not-a-pr` aborts, `canary-breach` kills the job.
- A fake that connects to the canary during a Bash call is killed, and so is one that connects before any tool call (amended by FIX-4).
- Cancel during a run stops the process tree and leaves an outcome of cancelled.
- The argv golden matches §7.3 exactly, including the scoped `--allowedTools` entries.
- S4 escape scripts ported as `live` tests (tag `live`, not run by `bin/check`), plus one live pre-flight canary run. Record every live call's cost in your report (the coordinator adds it to `docs/COSTS.md`).

**Out of scope:** the review handler and reconcile (WF-2), SSE endpoints (APP-2), the MCP transport (APP-5).

**Checks:** `CI=true ./gradlew :ai:check`, `bin/check`, `bin/check-ownership AI-4`.

**Report:** what was built, deviations, contract change requests, follow-ups, live costs.
