# findings

Finding store, merge of file and submissions, anchors, promotion, pending edits and export.

- **Public API:** `dev.joao.skeptic.findings`. Everything under `dev.joao.skeptic.findings.internal` is private to this module.
- **May depend on:** core, store, reviewfile.
- **Test:** `CI=true ./gradlew :findings:check`

## Factory

`FindingsModule.SCHEMA` (order 30), `store(dataSource, git, diffs, ids)` (the SQLite store as a `SubmissionSink` and a `FindingQuery`), `merger(dataSource, ids, anchorService)` (the two-argument form leaves file-only anchors alone, the app should move off it), `promoter()`, `pendingEdits(dataSource, git, ids, clock)`, `exporter(dataSource, pendingEdits, lint, clock)` (`lint` is `ReviewLint::lint`, one exporter per app) and `anchorStatuses(dataSource, key)`.

## Submissions (FIX-9)

- **Git first:** the sink checks a submission against git (blobs and the diff) before it opens its transaction, so a `git diff` never holds the app's only database connection. Diffs are cached for the last four (base, head) pairs.
- **Never a merged finding (F5-1):** a submission is recorded in `finding_submission` with its job and the commits its anchors were checked at (V3). It shows at once only for an id the PR has no finding for (a new `DRAFT`), or for a draft no merge has touched yet. A finding a review merged, decided ones included, changes only through `FindingMerger.mergeAndPersist(pr, view, job)`, which the review runs after promotion.
- **Caps per job (F3-5):** `SubmissionSink.MAX_FINDINGS_PER_JOB` (200 distinct ids, a resubmission is not counted) and `MAX_HINTS_PER_JOB` (100), counted in the database, so a restart and resume doesn't reset them. Past the cap a submission is rejected with a message the agent reads.

## Drafts and dispositions of a job that promoted nothing (FIX-11)

- **Discarded drafts (F9-1):** `SubmissionSink.discardDrafts(job)` deletes the live drafts (`SUBMISSION`, `DRAFT`) the job's submissions show. The review calls it when a job ends for good without promoting (cancelled, needs attention, aborted, failed). A budget-exceeded or interrupted job keeps them for its resume, and a promoted file whose merge failed keeps them for the re-merge. The submissions stay in `finding_submission`.
- **No inherited anchors (F9-1):** a `FILE_ONLY` finding whose row is still another job's live draft loses that draft's anchors, flow and `introduced` in the merge, since they were checked at that job's head and never promoted.
- **Merged dispositions only (F9-4):** the merge sets `disposition.merged` (V4) for the job's dispositions, and `latestDispositions` reads merged ones only.

## Submissions and the merge (DESIGN §7.7)

- **Per job:** every accepted `submit_finding` is stored in `finding_submission` (V2, V3) with its job id. `FindingQuery.submissions(job)` lists them in first-submission order, each in its latest form. Reconcile merges the review file with exactly these.
- **One finding per file id per PR:** a resubmission, or a later review's submission of an earlier finding, keeps the key, origin and status.
- **Merge:** reads the job's submissions from `finding_submission`, upserts by key and replaces each submitted finding's anchors and flow with the submission's. In the file means `OPEN` unless the user already decided. Submitted only stays a `DRAFT`. The `origin` column keeps the merge origin (`BOTH`, `FILE_ONLY`, `NOT_IN_FILE`), which `FindingQuery` reads as `FILE` or `SUBMISSION`.
- **Introduced:** `FindingView.introduced` is empty when nothing said, as for a finding only in the file.

## Pending edits (FIN-3, DESIGN §7.8)

API in `dev.joao.skeptic.findings.edits`, start at `PendingEdits`. For APP-3:

| Endpoint | Call | Refusal → status |
|---|---|---|
| `PATCH /api/findings/{key}` `accept` | `accept(key, FindingText, by)` | `EditOutcome.Refused.refusal()`: `NOT_FOUND` 404, `INVALID` 400, `CONFLICT` 409 |
| `PATCH` `void` | `voidFinding(key, reason, by)` | as above |
| `PATCH` `severity` | `changeSeverity(key, to, by)` | as above |
| `PATCH` `text` | `editText(key, EditPayload.Text, by)` | as above |
| `POST /api/prs/{n}/findings` | `add(pr, HumanFinding, by)` | as above |
| undo | `undo(EditId, by)` | as above |
| `Finding.pendingEdits` | `pending(pr)` or `pending(key)`, oldest first | |

- **Text is the skill's fields (wave M2a review, X-1):** a human finding and an accepted draft carry `FindingText` (title, `Where`, `What`, `Failure`, `Rule`). A text edit carries any of those. `Failure` is required outside Nitpicks (R012). Each value is one line: refused with a line break (`\R`), a control character, a field marker such as `**Status:**` or `**Rule**`, an id of another PR, or an id this PR has no finding for (X-3, R3-4, R3-5). Limits: title 200, fields 2,000, void reason 1,000.
- **Who takes what:** a finding in the file (`OPEN`, `REGRESSED`) takes void, severity and text. A draft the agent did not write takes accept, severity and text, and its edits wait until it is accepted. A human draft takes severity and text, and undoing its add removes it. A closed finding takes nothing.
- **One pending edit per kind:** a new severity or text edit replaces the pending one (`REPLACED`, a text edit keeps the fields it does not change). A second accept or void is a conflict.
- **Who and when:** every edit stores `by` and `createdAt`. Undo stores who and when it was closed. States: `PENDING`, `EXPORTED` (with the job), `UNDONE`, `REPLACED` (V5).
- **An added finding** is a `HUMAN` `DRAFT` row with no file id, and its lines as a stated `PRIMARY` anchor at the commit given (the lines are read from git to hash the quoted text).

## Export (FIN-3)

API in `dev.joao.skeptic.findings.export`: `Exporter.export(ExportRequest.humanPass(pr, reviewFile, job))` → `ExportResult`, and `Exporter.refusal(pr, reviewFile)` for the UI's read-only flag.

| Result | Meaning | Suggested status |
|---|---|---|
| `Exported(edits, newIds)` | promoted, edits marked exported by the job | 200 or job success |
| `NothingPending(waiting)` | nothing to write. `waiting` counts edits of drafts nobody accepted | 409 or no-op |
| `ReadOnly(errors)` | the file as it is fails the lint, so export is refused (DESIGN §7.8) | 409 with the lint errors |
| `LintFailed(errors, raw)` | the exported file failed the lint, nothing written | 409 |
| `Conflict(threeWayDiff)` | the file changed on disk during the export, nothing written | 409 |
| `Refused(reasons)` | no file, a file for another PR, an edit the file no longer allows, a linter that could not run | 409 or 500 |

- **Order:** under a per-PR lock held in the exporter, read the file once, lint it as it is, then apply text edits (`FieldEditor`, which replaces only the named fields, continuation lines included, and adds a missing one after the last field line), `insertFinding` for each added or accepted finding (ids allocated now from the file as read), `removeFinding` for each void, and `appendLogEntry` with a row for every id in `idsNeedingRows`. Closed ids keep their newest disposition, untouched open ones their status. Severity changes go through the log row, which writes the `Severity` line. Then lint against the file as read (`--previous`) and promote.
- **Entry:** `### <today> - human pass @ <Reviewed at head> (skill <Skill version>) - <Verdict>`, never dated before the newest entry. Metadata is not changed.
- **Store, in the promotion's transaction:** edits `EXPORTED` with the job, new file ids (a draft the agent numbered with the same id, which no file has, gives it up), statuses, severities and titles, and a merged `human` disposition per edited id. A refused promotion rolls it all back. An edit undone while the export ran makes it refuse.
- **`human pass` and the real lint:** `review_lint.py` accepts the kind only after SKL-2. Unit tests lint with `DocumentedRulesLint`, the skill test proves the same export lints clean as a `re-review`, and the `human pass` real-lint case is `@Disabled("SKL-2")`.

## Merge anchoring (FIN-3)

- **Findings only in the file** are anchored before the transaction at the heads the metadata names (`Reviewed at head`, `Base SHA`): from their `Where` (derived anchors), or, when the `Where` is the one the last merge stored (`finding.merged_where`, V5, N2-2), by carrying the stored anchors with `remapAll`. A carried anchor that is lost is kept at its old commit with `finding_anchor.status = LOST`, read with `FindingsModule.anchorStatuses` (for OpenAPI `Anchor.drifted`).
- **No guesses:** a `Where` longer than 2,000 characters or one that overflows the grammar gives no anchors (N2-1), as does a log entry head that is not in the clone (N2-3). An `InfrastructureException` from git loses that finding's anchors rather than failing the merge (N2-4).
- **Current severity (R3-1):** the newest log row `Severity changed from X to Y` gives the severity, else the id letter, because `ReviewFileView` does not carry the `Severity` line.
- **Origin:** a `HUMAN` finding stays `HUMAN` through later merges.
