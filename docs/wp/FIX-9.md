---
id: FIX-9
milestone: M1
depends: [FIX-5, FIX-6]
module: findings
owns:
  - "modules/findings/**"
  - "modules/jobs/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/cleanup/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/cleanup/**"
  - "modules/workflows/src/main/resources/db/workflows/V007__*.sql"
  - "modules/workflows/src/test/resources/review/**"
  - "modules/workflows/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/finding/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/job/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryFindings.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/SubmissionSinkContract.java"
sec: true
status: ready
---

**Goal:** fix the wave 3 review findings in findings, the job queue and the review handler, and close the M1 follow-ups in those modules.

**Read:** `docs/reviews/wave3-review-fable.md` (sections FIX-5, FIX-6, F3-5), the FIX-6 row of `docs/WORK.md`, `docs/wp/FIX-5.md`, `docs/wp/FIX-6.md`, the READMEs of `findings`, `jobs`, `workflows`, DESIGN §4, §5, §7.7, §12, `CLAUDE.md`.

**Coordinator grants:** additive changes to `core.finding` and `core.job` and their fakes and contracts.

**Deliver (each with a test that fails before the fix):**

- **F5-1 (high):** live submissions never change an existing finding. They go to the submissions table (and draft rows for new ids), and the merger applies them only after a successful promotion. Test: a re-review whose agent submits a changed `B1`, then is cancelled, ends needs-attention, or hits a promotion conflict: the promoted finding is unchanged.
- F5-2: read git before the write transaction and give the sink a cached diff (the store runs on the only DB connection).
- F5-4: an `Error` from a handler ends the job FAILED and the worker keeps going. F5-5 (jobs side): `JobsModule.costLedger` takes the cap (FIX-10 wires `skeptic.cost-cap`). F5-6 (queue): a new identical request after a cancel creates a new job, and `recover()` doesn't turn INTERRUPTED AI jobs into ABORTED just because no handler is registered yet.
- **F6-1:** `JobQueue.resume` accepts INTERRUPTED AI jobs, with a test through the queue (FIX-10 adds the API test). A shutdown flag on `JobContext` so the handler can tell shutdown from cancel, replacing FIX-6's row read.
- F6-4: a merge failure after promotion ends needs-attention `MERGE_FAILED` naming the path, and is re-merged on the next start. F6-6: unknown review params refused with `INVALID_PARAMS`.
- **Follow-ups:** a review section in `modules/workflows/README.md` (handler, V003, V006, params, reason codes, properties), and the 30-day expiry of run directories (DESIGN §5.5) as a cleanup in `workflows.cleanup` that FIX-10 schedules. It must never delete a run that a job, a finding anchor or a snapshot still uses.

**Checks:** `CI=true ./gradlew :findings:check :jobs:check :workflows:check`, `bin/check`, `bin/check-ownership FIX-9`.
