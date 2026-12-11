---
id: FIX-33
milestone: THR
depends: []
module: workflows, findings, app
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/ask/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/ask/**"
  - "modules/workflows/src/main/resources/db/workflows/V022__*.sql"
  - "fixtures/workflows/scenarios/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/thread/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/thread/**"
  - "modules/findings/src/main/java/dev/joao/skeptic/findings/internal/edits/SqlitePendingEdits.java"
  - "modules/findings/src/main/java/dev/joao/skeptic/findings/internal/edits/ProposalLapses.java"
  - "modules/findings/src/main/java/dev/joao/skeptic/findings/edits/**"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/*Proposal*.java"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/*Ask*.java"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/*Thread*.java"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/findings/AskRequests.java"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/findings/ProposalsController.java"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/findings/ThreadsController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/**/Threads*Test.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/**/Proposal*Test.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/**/Ask*Test.java"
  - "contracts/openapi.yaml"
  - "contracts/CHANGELOG.md"
sec: true
status: ready
---

**Goal:** the money, ending and proposal findings of `docs/reviews/waveTHR-review-fable.md`: **T4-1** (high), T4-2, T4-3, T4-4, T4-5, T4-6, T3-1, T2-5, T2-7, T5-2, T1-4 and C-1. The reviewer's scratch tests are in `/tmp/skeptic-thr-review` (`ScratchAskAbortTest` and its scenario). Use them as regression tests, rewritten into your owned paths.

**Deliver (each with a test that fails without it, asserting amounts, not presence):**
- **T4-1:** a reply that Skeptic stops (timeout, cancel, abort, shutdown) is charged what it spent. Use the larger of `callCostUsd` and the streamed estimate when no `result` arrived. If the estimate isn't exposed by `ai` (owned by AI-9 at the moment), report the one accessor you need instead of editing `ai`. **T4-6:** charge first, in a `finally`.
- **T4-2:** on `ABORTED`, lapse the job's proposals with a reason, and word the system message truthfully when a reply was already posted.
- **T4-3:** a note posted while the ask is queued never kills it silently. Compare only with later messages that asked, or set `answering` first so the thread is told.
- **T4-4:** the remainder reserves the grants of running jobs. `JobQueueImpl` is AI-9's for now, so implement the reservation where the budget is computed for asks (and report what the queue itself should do).
- **T4-5:** at start-up, ask runs left `RUNNING` are sealed with a system message, and their proposals attached and lapsed.
- **T3-1:** the token outlives the run's deadline by a margin.
- **T2-7:** the sealed check runs inside the write's transaction.
- **T2-5:** the basis holds the primary anchor, and the title for drafts.
- **T1-4:** the head goes on `PROPOSAL_MADE` and the agent's `MESSAGE_POSTED`.
- **T5-2:** ignore `head` for ASK at `POST /api/jobs`.
- **C-1:** `confirmStale` carries a digest of the `staleChanges` shown. When they moved, the answer is `PROPOSAL_STALE` again. Additive in `openapi.yaml`, with a CHANGELOG row.

**Parallel:** FIX-34 (findings export, rollback, events) and FIX-35 (frontend) run in parallel, as do AI-9 (ai, mcp.auth, app/mcp, JobQueue, Meta) and APP-7 (app overlay). Don't touch their files. If T2-6's export-side lapse needs a `ProposalLapses` method, FIX-34 calls the one you expose: agree the name through your reports.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership FIX-33`.
