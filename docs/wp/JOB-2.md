---
id: JOB-2
milestone: UX
depends: [FIX-29]
module: jobs
owns:
  - "modules/jobs/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/index/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/index/**"
  - "modules/workflows/src/test/**"
  - "modules/workflows/README.md"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/runner/**"
  - "modules/ai/README.md"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/DailyTask.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/IndexWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/JobsWiring.java"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/jobs/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/jobs/**"
  - "modules/app/src/test/resources/api/*.txt"
  - "contracts/openapi.yaml"
sec: false
status: ready
---

**Goal:** jobs that run when the Mac is available and account for its down times. The user's laptop sleeps and loses network, and every agent, build and job pauses then (`docs/WORK.md`, the 2026-12-10 notes: the "61-minute" index jobs were sleep). User decision: Skeptic never keeps the Mac awake (no power assertion, no `caffeinate`). It detects sleep, wake and network loss and behaves well across them.

**Read:** `docs/WORK.md` (the sleep and connectivity notes, the M3 index measurement), DESIGN §5 (jobs, states, recovery, cost control), §7 (the runner, resume), the `jobs`, `workflows`, `ai` and `app` READMEs, `JobQueueImpl`, `ClaudeRunner`, `ChildJvmIndexer`, `DailyTask`, `CLAUDE.md`.

**Deliver (each with a failing test first):**
- **Detecting down time:** a `Downtime` service in `jobs` (or `core` through a coordinator grant) that tells sleep from load by comparing the monotonic clock (`System.nanoTime`, which stops during sleep on macOS) with the wall clock (`Clock`) on a short tick: a wall-clock jump well beyond the monotonic delta is a sleep from A to B. It records each sleep (start, end) as a system event. Optionally, on macOS, it cross-checks `pmset -g log` through `ProcessRunner` (read-only, bounded), but the clock comparison must work on its own. Network loss is detected from the failures themselves (a connection refused or reset to the API, a DNS failure), not by polling outside services.
- **Run time:** every job records its active run time (monotonic) beside its wall-clock span, and the time spent asleep within it. The API and the UI show run time, with "paused while the Mac slept for 47 min" when there was a sleep.
- **Timeouts:** every job timeout counts run time only, never sleep. Audit the review runner, the index child, the sync and export processes, the MCP call timeout and the SSE heartbeats.
- **AI runs across sleep and network loss:** a `claude` call that fails or stalls because the Mac slept or the network dropped ends the job `INTERRUPTED` with a `PAUSED_BY_SLEEP` or `NETWORK_LOST` reason, resumable, never `FAILED`, and its spend is recorded once (no double charge on resume). After wake, with the network back, an interrupted job resumes by itself when the user started it in the same session, or waits for a click otherwise (say which, and why).
- **The nightly and other schedules:** a scheduled task that falls due during sleep runs once after a real wake with the network up, never in a 2 s DarkWake (skip work when the last wake is under a minute old and the display or user is idle, or defer until the machine has been awake for a minute). The index child must not start in a DarkWake.
- **Contract:** `Job` gains `runMs` and `sleptMs` (additive), and a `PAUSED_BY_SLEEP`, `NETWORK_LOST` reason code.

**Acceptance:** tests with a controllable monotonic and wall clock (no real sleep) for detection, timeouts, run time and schedules, a fake-claude scenario for a network loss mid-review that ends resumable and charges once. `bin/build-slot bin/check` green.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership JOB-2`.
