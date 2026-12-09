---
id: FIX-16
milestone: M2
depends: [FIX-13, FIX-14, WF-4]
module: findings
owns:
  - "modules/findings/**"
  - "modules/reviewfile/**"
  - "modules/jobs/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/export/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/export/**"
  - "modules/workflows/src/main/resources/db/workflows/V0*__*.sql"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/review/**"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/export/**"
  - "modules/workflows/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/finding/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/job/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryFindings.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/SubmissionSinkContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/FindingsContract.java"
sec: true
status: ready
---

**Goal:** the findings, export and review findings of `docs/reviews/waveM2c-review-fable.md` (FIX-13 section), plus the ports FIX-17 needs.

**Read:** that review, the M2b review, the FIX-13 brief and row, the READMEs of `findings`, `reviewfile`, `jobs`, `workflows`, DESIGN §5, §7.7, §7.8, `CLAUDE.md`. FIX-18 (index, graph, mcp) and UI-4 (frontend code screen) run in parallel. FIX-17 (app and frontend) follows you and wires what you expose.

**Deliver (each with a failing test first):**
- **F13-1 (medium):** lint the file as it is before anything lapses, and lapse nothing when the file is read-only, empty or fails lint. An edit lapses only when the log's newest row for its id closes the finding (or the finding was removed by a later review that read a whole, linting file). The cut-file scenarios from the review become tests.
- **F13-2 (medium, backend):** a port to list a PR's closed edits with their reason and when (`pending_edit.closed_reason`), for FIX-17 to serve. A review's own export outcome is kept so the review job's outcome can carry it.
- **F13-3 (low):** crash recovery when the staged hash is on disk: mark the attempt's edits still pending as exported, export only the rest, never abandon an attempt whose hash matches.
- **F13-4 (low, findings side):** cache `UNKNOWN` for a minute, never hold the lock while the linter runs (probe off the caller's thread, callers get the last answer or `UNKNOWN`), expose the rejection detail, and key the cache on a hash of the skill's `scripts/` directory, not one file.
- **F13-5 (medium):** `resume` compares the file on disk with the run's `previousSha256` before `claude` starts, and ends `FAILED` without spend (reason code) when it changed. A new review exports only after its prepare checks pass (snapshot, recording, pre-flight, budget). A port in `jobs` to dismiss a stopped review (`INTERRUPTED`, `BUDGET_EXCEEDED`) so it is no longer resumable, recorded as an event (also closes the F9-3 request for an ended job's status).
- **F13-6 (low):** the E-6 guard covers only rows whose human disposition closes the finding (or no disposition row is stored for an edit that decides none). The retitle-then-fixed scenario becomes a test.
- **F13-7 (low):** order a `Severity` line against log rows by entry position, not day.
- **F13-8 (low):** cut at `·` only when a field marker follows it.
- **F11-1, first path (open since M2a):** a new review started in place of a resume discards the old run's drafts.
- **Superseded runs:** a `PROMOTED_FILE_CHANGED` run no longer counts as resumable.

**Acceptance:** each item has a test that fails without the fix. `bin/check` green.

**Checks:** `CI=true ./gradlew :findings:check :reviewfile:check :jobs:check :workflows:check`, `bin/check`, `bin/check-ownership FIX-16`.
