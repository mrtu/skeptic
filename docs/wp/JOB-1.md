---
id: JOB-1
milestone: M1
depends: []
module: jobs
owns:
  - "modules/jobs/**"
sec: false
status: ready
---

**Goal:** the job engine every workflow runs on: persistent queue, deduplication, priorities, two executors, the per-PR writer lock, stage results, states, cancellation, recovery and the cost cap (DESIGN §5).

**Read:** DESIGN §5, §12 (job tables), §15, IMPLEMENTATION §2-5 and §8, `modules/jobs/README.md`, `modules/store/README.md`, `CLAUDE.md`.

**Consumes (do not edit):** `core.job` (`JobId`, `JobType`, `JobStatus`, `JobEvent`, `JobEvents`), `UlidGenerator`, `Clock`, `store` (data source, per-module Flyway runner, `TestDatabase`).

**Fakes:** `RecordingJobEvents`, `MutableClock` from core test fixtures. `TestDatabase` from store test fixtures.

**Deliver:**

- Flyway location `db/jobs`, history table `flyway_jobs`: `job`, `job_event`, `stage_result`, `cost_ledger` (DESIGN §12).
- `JobQueue`: enqueue with dedup on (type, PR, head SHA, params hash), priority (user, poller, nightly), FIFO within a priority.
- Executors: deterministic pool of 2, AI executor of 1. Job handlers are a `JobHandler` interface registered by type, so `workflows` plugs in later.
- Per-PR writer lock for `review` and `export`: a second job for the same PR waits in the queue, it doesn't fail, and doesn't block other PRs.
- Stage results: a handler records named stages, a re-run of a deterministic job skips completed stages.
- States and transitions from DESIGN §5.2, with illegal transitions rejected.
- Cancellation: a cancel signal handlers observe, plus a hook AI-4 will use to SIGTERM its process.
- Start-up recovery: `running` becomes `interrupted`. Deterministic jobs re-queue from their first incomplete stage. AI jobs are not restarted.
- Cost ledger: cap per PR head (default 30 USD, configurable), `remainingBudget(pr, head)`, per-call budget = min(type default, remaining) per DESIGN §5.6.
- `JobEvents` implementation writing `job_event` and fanning out to listeners (SSE comes in APP-2). Job id in the SLF4J MDC while a handler runs.

**Acceptance:**

- Two reviews on one PR run one after the other. Reviews on two PRs run in parallel only up to the AI executor's 1 worker, deterministic jobs on 2.
- Duplicate enqueue returns the existing job.
- Restart turns running jobs into `interrupted` and re-queues deterministic ones from the right stage.
- Cap arithmetic tests, including overshoot and exactly-at-cap.
- No `Thread.sleep` in tests; use latches and `MutableClock`.

**Out of scope:** REST and SSE (APP-2), concrete handlers (WF-*), Spring wiring (APP-1).

**Checks:** `CI=true ./gradlew :jobs:check`, `bin/check`, `bin/check-ownership JOB-1`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
