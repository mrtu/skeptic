# findings

Finding store, merge of file and submissions, anchors, promotion, pending edits and export.

- **Public API:** `dev.joao.skeptic.findings`. Everything under `dev.joao.skeptic.findings.internal` is private to this module.
- **May depend on:** core, store, reviewfile.
- **Test:** `CI=true ./gradlew :findings:check`

## Factory

`FindingsModule.SCHEMA` (order 30), `store(dataSource, git, diffs, ids)` (the SQLite store as a `SubmissionSink` and a `FindingQuery`), `merger(dataSource, ids)` and `promoter()`.

## Submissions and the merge (DESIGN §7.7)

- **Per job:** every accepted `submit_finding` is also stored in `finding_submission` (V2) with its job id. `FindingQuery.submissions(job)` lists them in first-submission order, each in its latest form. Reconcile merges the review file with exactly these.
- **One finding per file id per PR:** a resubmission, or a later review's submission of an earlier finding, keeps the key, origin and status.
- **Merge:** upserts by key, so a submission's anchors and flow survive. In the file means `OPEN` unless the user already decided. Submitted only stays a `DRAFT`. The `origin` column keeps the merge origin (`BOTH`, `FILE_ONLY`, `NOT_IN_FILE`), which `FindingQuery` reads as `FILE` or `SUBMISSION`.
- **Introduced:** `FindingView.introduced` is empty when nothing said, as for a finding only in the file.
