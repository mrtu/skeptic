---
id: FIX-13
milestone: M2
depends: [FIN-3, WF-3, FIX-12]
module: findings
owns:
  - "modules/findings/**"
  - "modules/reviewfile/**"
  - "modules/jobs/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/review/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/export/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/export/**"
  - "modules/workflows/src/main/resources/db/workflows/V009__*.sql"
  - "modules/workflows/src/test/**"
  - "modules/workflows/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/finding/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/job/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryFindings.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/SubmissionSinkContract.java"
sec: true
status: ready
---

**Goal:** the findings, export and review findings of `docs/reviews/waveM2b-review-fable.md` (sections FIN-3, WF-3, FIX-12, X-1).

**Read:** that review, the M2a review, the FIN-3, WF-3 and FIX-12 rows of `docs/WORK.md`, the READMEs of `findings`, `reviewfile`, `jobs`, `workflows`, DESIGN §5, §7.7, §7.8, `CLAUDE.md`. FIX-14 (app and frontend) and FIX-15 (index and graph) run in parallel.

**Deliver (each with a failing test first):**
- **W-1 (high):** a linter capability probe in `findings` (lint a tiny `human pass` file once, cached by the script's hash), exposed so the app can gate edits and export (FIX-14 wires the gate). Until the linter accepts `human pass`, `ExportBeforeReview` runs the review with the edits left pending (as it does for `READ_ONLY`), with an event saying why.
- **X-1:** the merge sets every finding's status from the file (in Findings: `OPEN` or `REGRESSED`, else the newest log disposition), including findings that left the file.
- **W-2:** an edit of a finding the file has closed lapses (`REPLACED` with a reason) and the export goes on with the rest.
- **W-3:** no export while the PR has a resumable review run (exporter and handler side, with a reason code). FIX-14 adds the API check.
- **E-1:** a text edit never removes a fence or the lines of a fenced block. Keep the pre-export bytes as a backup somewhere the user can find (say where in the README).
- **E-2:** a human finding keeps its stated anchor while its `Where` is unchanged (`merged_where` at export).
- **E-3 to E-7:** drafts' ids are not "known" ids, refuse `·` in values, record the staged hash before promoting so a re-run after a crash is idempotent, human disposition rows are not replaced by the agent, and either a verdict edit kind (using `setVerdict`) or a documented rule that a human pass keeps the verdict (choose, justify).
- **N12-1:** `ReviewHandler.abandoned` discards the job's drafts (FIX-14 passes the drafts sink to the cleanup). **N12-2:** `markInterruptedRuns` calls `RunLeftovers.sweep` for each interrupted run root. **N12-3, N12-4** in `reviewfile`. **F11-2**, **F9-3**.

**Checks:** `CI=true ./gradlew :findings:check :reviewfile:check :jobs:check :workflows:check`, `bin/check`, `bin/check-ownership FIX-13`.
