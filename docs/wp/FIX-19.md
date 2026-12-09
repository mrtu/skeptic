---
id: FIX-19
milestone: M3
depends: [FIX-16, WF-4]
module: workflows
owns:
  - "modules/findings/**"
  - "modules/jobs/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/export/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/export/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/index/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/index/**"
  - "modules/workflows/src/main/resources/db/workflows/V0*__*.sql"
  - "modules/workflows/src/test/**"
  - "modules/workflows/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/finding/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/job/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryFindings.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/SubmissionSinkContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/FindingsContract.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/ReviewWiring*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/InterruptedReview*.java"
sec: true
status: ready
---

**Goal:** the findings, jobs and workflows findings of `docs/reviews/waveM3-review-fable.md` (FIX-16 and WF-4 sections, except what FIX-20 takes).

**Read:** that review, the FIX-16 and WF-4 briefs and rows, the READMEs of `findings`, `jobs`, `workflows`, DESIGN §5, §7.7, §7.8, §9.2, §12, `CLAUDE.md`. FIX-20 (index, graph, mcp, code API, `IndexWiring`, process pipes) runs in parallel. FIX-21 (app API and frontend) follows.

**Deliver (each with a failing test first):**
- **F16-1 (medium):** `discardDrafts` keeps a draft with a pending edit (or the dismiss is refused with that reason). Also through `supersede`.
- **F16-2:** the start-up settle takes effect for a `RUNNING` row before the queue starts (or applies after `recover()`), with a test that starts from the row a crash leaves.
- **F16-3:** an edit whose id a linting file names nowhere lapses, a refusal only when a row keeps it open. README updated.
- **F16-4:** the three crash-recovery corners: recover before the empty check, abandon only when the file has the attempt's previous hash, store new ids in the attempt row.
- **F16-5:** `humanPass(wait)` with a positive wait starts or joins a probe instead of returning a kept `UNKNOWN`, the future completes in a `finally`, a rejected executor never runs the probe on the caller's thread.
- **WF4-1 (medium):** index jobs never hold a worker waiting: run them below user work and at most one `INDEX` running at a time, by the queue, not a lock inside `handle`. A test where an export enqueued after ten index jobs runs before them.
- **WF4-3:** keep master's tips the nightly indexed (not merge-bases), and skip the master part when git fails.
- **WF4-4:** bound the keep-set for PRs not synced recently, skip a commit whose latest run failed unless asked (`reindex`), a review job without a head falls back to the PR's latest snapshot.
- **Smaller:** `ReportJson` carries `skippedUnits` and `run`.

**Acceptance:** each item has a test that fails without the fix. `bin/check` green.

**Checks:** `CI=true ./gradlew :findings:check :jobs:check :workflows:check :app:check`, `bin/check`, `bin/check-ownership FIX-19`.
