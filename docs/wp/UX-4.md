---
id: UX-4
milestone: UX
depends: [FIX-22]
module: jobs
owns:
  - "modules/workflows/src/main/java/dev/joao/skeptic/workflows/internal/review/ProgressListener.java"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/trace/**"
  - "modules/workflows/src/main/resources/workflows/trace/**"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/internal/review/**"
  - "modules/jobs/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/job/JobEvents.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/job/JobEvent.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/RecordingJobEvents.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/JobJson.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/JobsController.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/JobEventsController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/jobs/JobsApiTest.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/jobs/JobEvents*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/jobs/TraceStep*.java"
  - "fixtures/jobs/**"
  - "modules/app/src/test/resources/api/*.txt"
sec: true
status: ready
---

**Goal:** what the live agent view and the jobs list need (UX §1.1 Jobs, §4, P4, P6): a structured `TraceStep` on job events, built from the parsed stream while the agent runs (tool, safe target, submissions, turns, tokens, an estimated cost), and model, effort, turns and tokens on the job list. Trace text is untrusted and goes to the browser, so it is security-sensitive.

**Read:** `docs/UX.md` §4 and §8, DESIGN §5, §7.6, §11.1, §11.4, §14, IMPLEMENTATION §2-5 and §8, the `jobs`, `ai` and `workflows` READMEs, `ProgressListener`, `ai.stream` (`AssistantMessageEvent`, `UserMessageEvent`, `ResultEvent`), `fixtures/stream-json/`, `JobEventStream`, `JobEventsController` (SSE with `Last-Event-ID`), `contracts/openapi.yaml` (`Job`, `JobEvent.detail`, `TraceStep`), `CLAUDE.md`.

**Consumes (do not edit):** `ai`, `contracts/openapi.yaml` (frozen in the UX contract commit), `ReviewHandler` (UX-2 owns it: keep `ProgressListener`'s constructor, or add one beside it).

**Coordinator grants:** additive `JobEvents.emit(job, type, summary, detail, traceOffset)` with `detail` a small immutable map or record serialised as JSON (the old methods kept as defaults), `JobEvent.detail()` optional, `RecordingJobEvents` to match. A `jobs` migration for the `detail` column.

**Deliver (each with a failing test first):**
- **Trace steps** (`internal.trace.TraceSteps`, called by `ProgressListener`):
  - Per `tool_use`: turn number, tool name, a target derived per tool (`Read`, `Edit`, `Write`: the path relative to the run's `repo/` or `work/`, anything else outside them shown as `(outside the run)`. `Grep`, `Glob`: pattern and path. `Bash`: the first line of the command, at most 120 characters. `Skill`: its name. `mcp__skeptic__submit_finding`: kind `SUBMISSION` with the finding ID and title. `submit_hint`: its kind. `submit_disposition`: the ID and disposition. Other MCP tools: their name only).
  - Per `tool_result`: the outcome (`OK`, `ERROR`, `DENIED`) linked to its `tool_use` id, as an update event.
  - Per assistant message: `USAGE` with cumulative tokens in and out and `costUsd` estimated from a price table (`workflows/trace/prices.json`, per model, input, output, cache read and write), `estimated: true`. The `result` event's real cost replaces it with `estimated: false`.
  - Assistant text: kind `TEXT` with the first 200 characters.
  - Every string: control characters (C0, C1 except tab and newline), ANSI escapes and bidi overrides removed, cut at its limit, never HTML-escaped on the server (the client renders text).
  - Rate: at most 20 events a second per job, coalescing `USAGE` updates.
- **Storage and SSE:** `job_event.detail` (JSON, at most 2 KB), returned by `/api/jobs/{id}` `recentEvents` and the SSE `job-event` data, replayed on `Last-Event-ID`.
- **Job list:** `model`, `effort`, `turns`, `tokens` on `Job` in `/api/jobs` and `/api/jobs/{id}`, filled from the job row, absent for non-AI jobs.
- README: the trace step kinds and their limits.

**Acceptance:**
- Trace step tests over every `fixtures/stream-json/` trace: expected step sequences (golden), turn counts equal to the `result`'s `num_turns`, final cost equal to `total_cost_usd`.
- Hostile tool inputs: a path with `../`, a path outside the run, a Bash command with ANSI escapes, a 10 KB grep pattern, a finding title with HTML and bidi characters, all cut and cleaned, none rejected as an error.
- SSE test: a client reconnecting with `Last-Event-ID` receives the missed steps with their `detail`. The rate cap coalesces a burst of 500 usage events.
- `JobsApiTest`: the new `Job` fields validate against the contract.
- No test runs `claude`.

**Out of scope:** the UI (UX-7), stage timings (already served), the trace slice endpoint (unchanged).

**Checks:** `CI=true ./gradlew :core:check :jobs:check :workflows:check :app:check`, `bin/check`, `bin/check-ownership UX-4`. A second review by a fresh agent with the diff and DESIGN §14 before merge.

**Report:** what was built, deviations, contract change requests, follow-ups.
