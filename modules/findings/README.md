# findings

Finding store, merge of file and submissions, anchors, promotion, pending edits and export.

- **Public API:** `dev.joao.skeptic.findings`. Everything under `dev.joao.skeptic.findings.internal` is private to this module.
- **May depend on:** core, store, reviewfile.
- **Test:** `CI=true ./gradlew :findings:check`

## Factory

`FindingsModule.SCHEMA` (order 30), `store(dataSource, git, diffs, ids)` (the SQLite store as a `SubmissionSink` and a `FindingQuery`), `merger(dataSource, ids)` and `promoter()`.

## Submissions (FIX-9)

- **Git first:** the sink checks a submission against git (blobs and the diff) before it opens its transaction, so a `git diff` never holds the app's only database connection. Diffs are cached for the last four (base, head) pairs.
- **Never a merged finding (F5-1):** a submission is recorded in `finding_submission` with its job and the commits its anchors were checked at (V3). It shows at once only for an id the PR has no finding for (a new `DRAFT`), or for a draft no merge has touched yet. A finding a review merged, decided ones included, changes only through `FindingMerger.mergeAndPersist(pr, view, job)`, which the review runs after promotion.
- **Caps per job (F3-5):** `SubmissionSink.MAX_FINDINGS_PER_JOB` (200 distinct ids, a resubmission is not counted) and `MAX_HINTS_PER_JOB` (100), counted in the database, so a restart and resume doesn't reset them. Past the cap a submission is rejected with a message the agent reads.

## Submissions and the merge (DESIGN §7.7)

- **Per job:** every accepted `submit_finding` is stored in `finding_submission` (V2, V3) with its job id. `FindingQuery.submissions(job)` lists them in first-submission order, each in its latest form. Reconcile merges the review file with exactly these.
- **One finding per file id per PR:** a resubmission, or a later review's submission of an earlier finding, keeps the key, origin and status.
- **Merge:** reads the job's submissions from `finding_submission`, upserts by key and replaces each submitted finding's anchors and flow with the submission's. In the file means `OPEN` unless the user already decided. Submitted only stays a `DRAFT`. The `origin` column keeps the merge origin (`BOTH`, `FILE_ONLY`, `NOT_IN_FILE`), which `FindingQuery` reads as `FILE` or `SUBMISSION`.
- **Introduced:** `FindingView.introduced` is empty when nothing said, as for a finding only in the file.
