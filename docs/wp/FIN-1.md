---
id: FIN-1
milestone: M1
depends: [RVF-1]
module: findings
owns:
  - "modules/findings/**"
sec: false
status: ready
---

**Goal:** the finding store. Findings get surrogate keys in SQLite, the review file and the agent's MCP submissions are merged by file ID, and a staged review file is promoted over the real one only when the real one hasn't changed since the job started.

**Read:** DESIGN §3 (D8), §7.7 (steps 4 to 6 and the merge table), §8.2, §12, §15, IMPLEMENTATION §2-5 and §8, `modules/findings/README.md`, `modules/reviewfile/README.md` and its public API, `CLAUDE.md`.

**Consumes (do not edit):** `core.finding` (`SubmissionSink`, `FindingQuery`, `FindingSubmission`, `DispositionSubmission`, `HintSubmission`, `FindingView`, `FindingStatus`, `FindingOrigin`, `SubmissionResult`, `ReviewScope`, `AnchorInput`), `core.model`, `SubmissionSinkContract`, the `reviewfile` public API (`ReviewFileParser`, `ReviewFileView`, `Finding`, `LogEntry`), `store` (`TestDatabase`, Flyway per module), `UlidGenerator`, `Clock`.

**Fakes:** `InMemoryFindings` as the reference for `SubmissionSink` and `FindingQuery`. `TestDatabase` from `testFixtures(project(":store"))`.

**Deliver:**

- Flyway migrations under `db/findings` for `finding`, `finding_anchor`, `finding_flow`, `disposition`, `hint` and `review_file` (DESIGN §12). `pending_edit` may wait for FIN-3. No foreign keys to other modules' tables.
- A JDBC repository and the SQLite implementations of `SubmissionSink` and `FindingQuery`.
- `FindingMerger`: one method from (parsed `ReviewFileView`, submissions for the job) to merged findings, following the DESIGN §7.7 table. In file and submitted: text from the file, anchors and flow from the submission, mismatch flags for severity, title, or a primary anchor outside the `Where` range. In file only: no anchors yet (FIN-2 derives them), flow marked absent. Submitted only: a draft with origin "not in file". Stable surrogate keys across re-reviews, keyed by file ID per PR.
- `Promoter`: given the staged file, the target path and the `previous.md` bytes (or "was absent"), under a caller-held lock. Compare the target's current bytes, then write to a temporary file in the target directory and `ATOMIC_MOVE` over it. On mismatch, write nothing and return a conflict with a three-way diff (previous, current, staged) as text. Never follow a symlink at the target.

**Acceptance:**

- `SqliteFindingsTest extends SubmissionSinkContract` passes.
- One test per merge case, including each mismatch flag and a re-review that keeps keys.
- Promotion: absent and still absent, unchanged, changed during the job (never overwritten, conflict returned), target appeared during the job, target is a symlink (refused), temporary file left behind by a failed move is cleaned up.
- No test needs the corpus or the skill. Use `fixtures/review-files/` and the RVF-1 parser.

**Out of scope:** anchors from `Where` and remapping (FIN-2), pending edits and export (FIN-3), the lock itself (JOB-1 owns PR locks, take it as a parameter or precondition).

**Checks:** `CI=true ./gradlew :findings:check`, `bin/check`, `bin/check-ownership FIN-1`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
