# findings

Finding store, merge of file and submissions, anchors, promotion, pending edits and export.

- **Public API:** `dev.joao.skeptic.findings`. Everything under `dev.joao.skeptic.findings.internal` is private to this module.
- **May depend on:** core, store, reviewfile.
- **Test:** `CI=true ./gradlew :findings:check`

## Factory

`FindingsModule.SCHEMA` (order 30), `store(dataSource, git, diffs, ids)` (the SQLite store as a `SubmissionSink` and a `FindingQuery`), `merger(dataSource, ids, anchorService)` (the two-argument form leaves file-only anchors alone, the app should move off it), `promoter()`, `pendingEdits(dataSource, git, ids, clock)`, `exporter(dataSource, pendingEdits, lint, clock)` (`lint` is `ReviewLint::lint`, one exporter per app), `linterProbe(lint, skillDir, clock, executor)` (W-1, F13-4, one per app, and the older `linterProbe(lint, script)`), `anchorStatuses(dataSource, key)`, `reviewDrafts(...)` (the draft store, below) and `findingCounts(dataSource)` (U7-6: open findings per PR and severity in one `GROUP BY`, for the queue).

## Submissions (FIX-9)

- **Git first:** the sink checks a submission against git (blobs and the diff) before it opens its transaction, so a `git diff` never holds the app's only database connection. Diffs are cached for the last four (base, head) pairs.
- **Never a merged finding (F5-1):** a submission is recorded in `finding_submission` with its job and the commits its anchors were checked at (V3). It shows at once only for an id the PR has no finding for (a new `DRAFT`), or for a draft no merge has touched yet. A finding a review merged, decided ones included, changes only through `FindingMerger.mergeAndPersist(pr, view, job)`, which the review runs after promotion.
- **Caps per job (F3-5):** `SubmissionSink.MAX_FINDINGS_PER_JOB` (200 distinct ids, a resubmission is not counted) and `MAX_HINTS_PER_JOB` (100), counted in the database, so a restart and resume doesn't reset them. Past the cap a submission is rejected with a message the agent reads.

## Drafts and dispositions of a job that promoted nothing (FIX-11)

- **Discarded drafts (F9-1):** `SubmissionSink.discardDrafts(job)` deletes the live drafts (`SUBMISSION`, `DRAFT`) the job's submissions show. The review calls it when a job ends for good without promoting (cancelled, needs attention, aborted, failed), and when it is cancelled while queued (`ReviewHandler.abandoned`, N12-1). A budget-exceeded or interrupted job keeps them for its resume, and a promoted file whose merge failed keeps them for the re-merge. The submissions stay in `finding_submission`.
- **The user's drafts (wave M3 review, F16-1):** a draft with a `PENDING` edit (accepted, retitled, reweighted) is the user's, and no discard removes it, so dismissing a stopped review or starting a new one in its place never leaves an accept pointing at nothing. Once its last pending edit is undone, a draft every submitting job has discarded is deleted by the undo itself, and one a job still holds goes with that job's discard (wave M3b review, N19-2). Another job's submission of the same file id never reshapes it: it gets a finding of its own, and the kept draft gives up the id, which an export allocates afresh anyway (N19-1). The merge does the same for a file finding of that id when the merging job never submitted the draft, so a review whose file has its own id never takes the user's edits onto a finding the user never saw (wave UXa review, F22-1, `findings.merge.KeptDraftMergeTest`).
- **Shared drafts (F11-2):** a discard marks the job's submissions `discarded` (V8) and leaves a draft another job also submitted and has not discarded, since that job may resume: the last of them to discard removes it. A job that submits again holds its drafts again. Rows from before V8 count as discarded.
- **No inherited anchors (F9-1):** a `FILE_ONLY` finding whose row is still another job's live draft loses that draft's anchors, flow and `introduced` in the merge, since they were checked at that job's head and never promoted.
- **Merged dispositions only (F9-4):** the merge sets `disposition.merged` (V4) for the job's dispositions, and `latestDispositions` reads merged ones only.

## Submissions and the merge (DESIGN §7.7)

- **Per job:** every accepted `submit_finding` is stored in `finding_submission` (V2, V3) with its job id. `FindingQuery.submissions(job)` lists them in first-submission order, each in its latest form. Reconcile merges the review file with exactly these.
- **One finding per file id per PR:** a resubmission, or a later review's submission of an earlier finding, keeps the key, origin and status.
- **Merge:** reads the job's submissions from `finding_submission`, upserts by key and replaces each submitted finding's anchors and flow with the submission's. Submitted only stays a `DRAFT`.
- **Status from the file (wave M2b review, X-1):** every finding of the PR takes its status from the file the merge reads. In the Findings section means `OPEN`, or `REGRESSED` when its `Status` says so, whatever the store said before (a finding the user voided and the agent raised again is open). A finding that left the Findings section takes the newest disposition the log gives it (`FIXED`, `NOT_RELEVANT`, `VOIDED`...). A draft keeps its status, and an id the log never names keeps the one it has. `PendingEdits` refuses an edit of a closed finding. The `origin` column keeps the merge origin (`BOTH`, `FILE_ONLY`, `NOT_IN_FILE`), which `FindingQuery` reads as `FILE` or `SUBMISSION`.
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

- **Text is the skill's fields (wave M2a review, X-1):** a human finding and an accepted draft carry `FindingText` (title, `Where`, `What`, `Failure`, `Rule`). A text edit carries any of those. `Failure` is required outside Nitpicks (R012). Each value is one line: refused with a line break (`\R`), a control character, a field marker such as `**Status:**` or `**Rule**`, an id of another PR, or an id this PR has no finding for (X-3, R3-4, R3-5). A draft's id is not a finding of the PR here: no file has it, so the export could not log it (E-3). A field value (not a title or a void reason) is also refused with a `·`, which ends a field in the file, so the rest would not read back (E-4). Limits: title 200, fields 2,000, void reason 1,000.
- **Who takes what:** a finding in the file (`OPEN`, `REGRESSED`) takes void, severity and text. A draft the agent did not write takes accept, severity and text, and its edits wait until it is accepted. A human draft takes severity and text, and undoing its add removes it. A closed finding takes nothing.
- **One pending edit per kind:** a new severity or text edit replaces the pending one (`REPLACED`, a text edit keeps the fields it does not change). A second accept or void is a conflict.
- **Who and when:** every edit stores `by` and `createdAt`. Undo stores who and when it was closed. States: `PENDING`, `EXPORTED` (with the job), `UNDONE`, `REPLACED` (V5).
- **Closed edits (wave M2c review, F13-2):** `closed(pr)` and `closed(key)` list the edits that are no longer pending, the most recently closed first, as `ClosedEdit(edit, state, closedBy, closedAt, exportedBy, reason)`. `reason` is `pending_edit.closed_reason`, present only for an edit an export closed because the file had closed its finding (`lapsed()`). For FIX-17 to serve, so a lapse inside a review's own export is shown.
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
| `Refused(reasons)` | no file, a file for another PR, a linter that could not run | 409 or 500 |

`Exported.lapsed()` and `NothingPending.lapsed()` list the edits the export closed because the file had closed their finding (`ExportResult.Lapsed(edit, reason)`, W-2).

- **Order:** under a per-PR lock held in the exporter, read the file once, lint it as it is, then apply text edits (`FieldEditor`, which replaces only the named fields, continuation lines included, and adds a missing one after the last field line), `insertFinding` for each added or accepted finding (ids allocated now from the file as read), `removeFinding` for each void, and `appendLogEntry` with a row for every id in `idsNeedingRows`. Closed ids keep their newest disposition, untouched open ones their status. Severity changes go through the log row, which writes the `Severity` line. Then lint against the file as read (`--previous`) and promote.
- **Entry:** `### <today> - human pass @ <Reviewed at head> (skill <Skill version>) - <Verdict>`, never dated before the newest entry. Metadata is not changed.
- **Store, in the promotion's transaction:** edits `EXPORTED` with the job, new file ids (a draft the agent numbered with the same id, which no file has, gives it up), statuses, severities and titles, and a merged `human` disposition per edited id. A refused promotion rolls it all back. An edit undone while the export ran makes it refuse.
- **Stale edits lapse (wave M2b review, W-2, F13-1):** an edit of a finding the file has closed is closed `REPLACED`, `closed_by` the export's job, with the reason in `pending_edit.closed_reason` (V6). Closed means the Findings section no longer has its id and either the log's newest row for the id closes it (Fixed, Not relevant, Voided) or the store has it closed (a later review's merge of a whole, linting file). The file is linted as it is first: a file that fails (empty, cut short, half written) or cannot be read is read-only and lapses nothing. An id missing from the Findings section whose newest row keeps it open lapses nothing either, the export refuses. One the file names in no row at all (a fresh initial review in place of the old file) lapses, with "its review log names it nowhere" as the reason (wave M3 review, F16-3). The export goes on with the other edits. A lapse is kept whatever the rest of the export does, so one stale edit never blocks every later export and review.
- **Backup (E-1):** before it promotes, the export keeps the bytes it replaces at `<reviews dir>/.skeptic-backups/<review file stem>.<job id>.md` (`ExportBackups`), removed again when the promotion is refused. Another step of the same job keeps its own backup beside it, `ExportBackups.of(file, job, step)` (`<stem>.<job id>.<step>.md`, the carry forward's is `ExportBackups.CARRY`), so the export inside a carry never loses the file as it was before both (wave UXa review, UX1-3). The 20 newest per review file are kept. An export job has no run directory, so this is where to find the file as it was before an export. The skill and Skeptic look for review files only at the top of the reviews directory.
- **Fenced blocks (E-1):** a text edit replaces a field's continuation lines up to a code fence. A fence and the lines of a fenced block are never removed, nor read as fields.
- **Staged hash first (E-5):** the attempt (job, staged file's SHA-256, the file as read, the edit ids) is committed to `export_attempt` (V7) before the promotion's transaction. A process stopped between the rename and the commit leaves it `STAGED`: the next export of the PR finds the file on disk has that hash and completes the store from it (edits `EXPORTED` by the first job) instead of writing the edits again. The attempt's edits still pending are marked exported, what it changed is stored from all the edits it wrote (one replaced or undone since is in the file all the same), and the edits made since are exported on top of it in the same call (F13-3). An attempt whose hash is on disk is never abandoned. Since F16-4 (V9) the attempt also keeps the staged file and the ids it gave: the recovery runs even when nothing is pending (every edit of the attempt undone since), a file changed after the promotion counts as promoted when it has the log entries the attempt added, only a file with the bytes the attempt read, or one without its entries, means it never promoted (`ABANDONED`), and each added finding is stored under the id the attempt gave it, even when another add of the attempt was undone since. An attempt from before V9 whose file is neither its staged nor its previous bytes stays `STAGED`. An attempt that leaves `STAGED` (`DONE`, `REFUSED`, `ABANDONED`) drops both copies of the file (wave M3b review), so the table grows by a small row per export, not by two review files.
- **Human anchors (E-2):** an added or accepted finding gets `merged_where` set to the `Where` the export wrote, so the next merge carries its stated anchor while the `Where` is unchanged, rather than reading the `Where` again at the head of the `human pass` entry (the file's head, not the one the user anchored at).
- **The reviewer's dispositions (E-6):** when the review job exported (`by = human`), the agent's `submit_disposition` of the same id in that job is rejected with a message to carry the reviewer's decision forward, so the human row stays. Only a row that closes the finding (a void) is guarded: a text or severity edit is stored as `Open` and decides nothing, so the agent's disposition replaces it (F13-6).
- **The verdict (E-7):** a human pass keeps the verdict, in the metadata, the entry heading and `## Verdict`, even when it closes every finding that justified it. Chosen over a verdict edit: a human pass reviews no code ("No code was reviewed in this pass"), the verdict is the judgement of the last review of the code, and the review that follows an export decides it again. `ReviewFileEditor.setVerdict` stays for a later verdict edit kind.
- **`human pass` and the real lint:** `review_lint.py` accepts the kind only after SKL-2. Unit tests lint with `DocumentedRulesLint`, the skill test proves the same export lints clean as a `re-review`, and the `human pass` real-lint case is `@Disabled("SKL-2")`.

## Linter probe (wave M2b review, W-1, F13-4)

For FIX-14's gate on edits and export. The app should share one `FindingsModule.linterProbe(ReviewLint::lint, skillDir, clock, executor)`, then ask `probe.humanPass()` on a request thread and `probe.humanPass(wait)` in a job:

- Returns `LinterProbe.HumanPass(support, detail, scriptSha256, errors)`. `support` is `ACCEPTED` (the linter passed a tiny file with a `human pass` entry, appended by the same editor an export uses), `REJECTED` (it failed that file and passed the same file without the entry: before SKL-2, `errors` has the lint errors as `<rule>: <message>` and `detail` says the same in a sentence) or `UNKNOWN` (the linter could not run, the script could not be read, it failed the probe's own base file, or the probe is still running). `accepted()` is `support == ACCEPTED`.
- **Off the caller's thread (F13-4):** the probe runs on the executor, never under the probe's lock. `humanPass()` answers at once with the last answer for the scripts as they are, else `UNKNOWN` ("being probed") and starts one probe. `humanPass(wait)` waits up to `wait` for it, and with a positive `wait` it never takes a kept `UNKNOWN`: it starts or joins a probe, so a review started within a minute of a failed probe probes again rather than skip its export (F16-5). One probe runs at a time per content of the scripts. A probe that ends on an `Error` still answers its waiters (`UNKNOWN`) and frees the key, and an executor that rejects the probe gives `UNKNOWN` ("could not be started"), never a probe on the caller's thread (F16-5).
- **Cached by the skill's `scripts/` directory (F13-4):** the key is the SHA-256 of every regular file there (path and bytes), so an edited `review_lint.py` or a module it imports is probed again without a restart. `UNKNOWN` is kept for a minute (`HumanPassProbe.UNKNOWN_KEPT`), so a linter that times out is not run for every request. Two lint runs per probe, about a second.
- **The older form** `FindingsModule.linterProbe(lint, script)` probes on the caller's thread, keyed on the script's bytes, with `UNKNOWN` never kept. The app no longer uses it: its wiring (`FindingsApiConfig.probe`) and its tests use the form above (FIX-17, FIX-21). `/api/meta` says `editsProbing` while the answer is `UNKNOWN`, so the UI asks again.
- Gate everything that would export unless `accepted()`: the export job ends `NEEDS_ATTENTION: LINTER_REJECTS_HUMAN_PASS`, and a review runs with the edits pending (`modules/workflows/README.md`). `LinterProbe.accepting()` is the probe of a test or of a lint known to accept the kind.
- The skill test `ExportLintSkillTest.theLinterProbeDecidesAgainstTheRealLinter` proves the probe's base lints clean with the real linter, so the probe decides. The probe lints as skill version 2026-01-01: a linter that gates rules by version is not probed at the user's version.

## Merge anchoring (FIN-3)

- **Findings only in the file** are anchored before the transaction at the heads the metadata names (`Reviewed at head`, `Base SHA`): from their `Where` (derived anchors), or, when the `Where` is the one the last merge stored (`finding.merged_where`, V5, N2-2), by carrying the stored anchors with `remapAll`. A carried anchor that is lost is kept at its old commit with `finding_anchor.status = LOST`, read with `FindingsModule.anchorStatuses` (for OpenAPI `Anchor.drifted`).
- **No guesses:** a `Where` longer than 2,000 characters or one that overflows the grammar gives no anchors (N2-1), as does a log entry head that is not in the clone (N2-3). An `InfrastructureException` from git loses that finding's anchors rather than failing the merge (N2-4).
- **One carry per merge (wave UXb review, F24-4):** the findings whose anchors are carried go through one `remapAll`, and the service maps a pair of commits git failed on (a diff that timed out or is over its cap) once per call, so eight findings cost one 30-second timeout under the PR lock, not eight.
- **Why lost (F24-3):** a lost `RemappedAnchor` says `lostBecause`: `NOT_FOUND` when the mapping ran and the lines are gone or their text differs, `UNMAPPABLE` when git could not map or read them (the anchor's commit or file not in the clone, a failed diff or blob read). "Since the last review" reads `CODE_CHANGED` from `NOT_FOUND` only.
- **Current severity (R3-1, N12-3):** the view's severity, which reads the `Severity` line and the log rows together (`modules/reviewfile/README.md`). The export logs a change from that severity too.
- **Origin:** a `HUMAN` finding stays `HUMAN` through later merges.

## Review drafts (UX-5, FIX-25, FIX-29)

API in `dev.joao.skeptic.findings.draft`, start at `ReviewDrafts` (its comment has the life of a draft). Factory: `FindingsModule.reviewDrafts(dataSource, snapshots, findings, reviews, anchors, git, diffs, pending, clock)`. Table `review_draft` (V10, V11), one row per PR and head, the PR's current draft the row with the highest version. Nothing here is ever sent to GitHub (N2).

- **Generated** from the promoted review file, the store's findings and the PR's pending human-pass edits (UX5-4): Summary and Verdict as the body, the event from the verdict (with no metadata row, the Verdict section's first bold word), a line comment per open or regressed blocker and warning at its primary anchor carried to the draft's head, the rest in the body. At most 200 comments, GitHub's limit, the rest under "Other findings" in the body.
- **Untouched** (every part the agent's, nothing posted, no generated comment deleted, the event as generated) is generated again on a read when the file's bytes, the head or the pending edits are not the ones it was generated from (UX5-2, F25-2). The edits are kept as a digest of each edit's id, finding and payload (`generated_edits_sha256`, V11). A row from before V11 has none and is generated again once.
- **Touched** is kept, and `reviewChanged` says the file or the pending edits moved since, so the client offers a regenerate.
- **Regenerate** rebuilds the agent's parts, keeps every edited and human part, keeps a deleted generated comment deleted, and lists what changed (`changed`), what the user's edit kept out (`kept`) and the new comments 200 left out (`dropped`).
- **Save** takes the whole draft at the version read, checks each comment against the PR's diff at its head (a file the PR changed, a line in the file, the side the change has), and may move the draft to the latest head, carrying each comment sent back at its old lines (UX5-1). Git is read before the write's transaction, which only checks the version and writes.
- **Git failures:** a diff git can't give (over 16 MiB, a timeout) is an `InfrastructureException`, the app's `DIFF_UNAVAILABLE` 503.
