---
id: FIX-5
milestone: M1
depends: [JOB-1, APP-2, APP-5, WF-2, FIN-1]
module: jobs
owns:
  - "modules/jobs/**"
  - "modules/findings/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/security/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/mcp/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/wiring/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/config/**"
  - "modules/app/src/test/**"
  - "modules/app/src/main/resources/application*.yaml"
  - "modules/app/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/job/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/finding/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryFindings.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/SubmissionSinkContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/RecordingJobEvents.java"
  - "contracts/openapi.yaml"
sec: true
status: ready
---

**Goal:** fix the job queue, API, findings and review-handler issues from the Fable review of wave 2b and the requests of WF-2 and APP-6, so the M1 slice works end to end through `bin/skeptic`.

**Read:** `docs/reviews/wave2b-review-fable.md` (sections APP-2, APP-5, Coordinator commits, X1, X2), `docs/reviews/wave2c-review-fable.md` (C2, C4, A1), the WF-2 and APP-6 rows and the open questions in `docs/WORK.md`, `docs/wp/WF-2.md`, `docs/wp/APP-2.md`, `docs/wp/APP-6.md`, the READMEs of `jobs`, `findings`, `workflows` and `app`, DESIGN §5, §7.7, §12, §13, §14, `CLAUDE.md`.

**Coordinator grants:** additive changes to `core.job` and `core.finding`, their fakes and contracts, and `contracts/openapi.yaml`. List them in your report for the contract change log.

**Deliver (each with a test that fails before the fix):**

- **Job outcomes (WF-2 request 1):** a handler can end a job as needs-attention, aborted or budget-exceeded with a reason (for example a typed `JobOutcome` return or exception), cost is recorded in the ledger whatever the outcome, and `/api/jobs/{id}/resume` resumes a budget-exceeded review. FIX-6 moves `ReviewHandler` to it after you merge: keep the API small and documented in the `jobs` README. Also cover the wave 2c C2 consequences at the queue level (resume of a budget-exceeded job, ledger rows for every ending with a cost).
- **Queue (2b C1-C4 and the out-of-scope notes):** cancel never overwrites a terminal status (conditional update, false on zero rows), `close()` cancels every running context and waits, the PR lock is released on every path, workers skip jobs whose lock is busy, a cancelling job still deduplicates, NEEDS_ATTENTION and INTERRUPTED don't block a new job.
- **SSE (2b J1, J2):** status and terminal event written together, the stream ends only after a terminal event was sent, sends don't block a shared small pool.
- **API (2b J3, J4, APP-6 requests):** `enqueue` reports created or existing, `LIMIT` queries for events and lists, serve `POST /api/session` per the contract (APP-6 blocker: `bin/skeptic` needs it), a typed problem code for "no handler for this job type".
- **Security (2b X2, P1):** the loopback filter checks the peer address for every request. A per-token share of the MCP call slots, and the timeout message says the call may still complete.
- **Shutdown (2b X1, C2):** the app calls `ClaudeRunner.close()` (FIX-4 adds it, use it if merged, otherwise leave a clearly marked hook) and the queue's `close()` on context stop.
- **Findings (WF-2 request 2, 3):** `FindingQuery.findings(pr)` works after a merge (`MergeOrigin` names, nullable `introduced`), merge keeps the submission's anchors (no `INSERT OR REPLACE` that deletes them), submissions carry the job id so `ReviewSubmissions` can go.
- **Config:** move `skeptic.git.*`, `skeptic.sync.*`, `skeptic.mcp.*`, `skeptic.review.*`, `skeptic.vertex.*` into `SkepticProperties`, validated at start-up.

**Do not touch:** `ReviewWiring`, `workflows/review` (FIX-6). Serve `reviewFilePath` in `/api/prs/{n}` from the review storage if a public read API exists, else note it for FIX-6 (wave 2c A1).

**Out of scope:** stream parser and runner internals (FIX-4), sync (FIX-2), mcp tools (FIX-3).

**Checks:** `CI=true ./gradlew :jobs:check :findings:check :workflows:check :app:check`, `bin/check`, `bin/check-ownership FIX-5`.
