# Wave M2c review

Scope: `a741982^..880c60a` on `master`. I read the four briefs, the M2b and M2a reviews, DESIGN §4, §5, §7.7-7.9, §8, §9, §11, §13 and §14, IMPLEMENTATION §2-5 and §8, the module READMEs, the tracker and both contracts, then the main sources and tests the wave changed. Nothing in the repository was edited.

What I ran:
- `CI=true ./gradlew --offline :<module>:check`, one at a time, for `core`, `reviewfile`, `findings`, `graph`, `index`, `mcp`, `workflows`, `app` and `ai`. All exit 0.
- Vitest in `frontend` (22 files, 236 tests, all passed).
- Three scratch harnesses outside the repository, against the compiled classes and test fixtures of `findings`, `workflows` and `mcp` with `graph`.

Master moved during the review (WF-4, then APP-4 at 01:05). The Gradle runs used the working tree, so `workflows` and `app` include WF-4's suites. No file of `core`, `reviewfile`, `findings`, `graph`, `index`, `mcp`, `ai` or `frontend` differs from `880c60a`. Line numbers below are valid at `880c60a`.

How findings are marked:
- **Confirmed by running** - a Gradle run or a scratch experiment showed it.
- **Confirmed by reading** - traced in code, not executed.
- **Suspicion** - could not be proved either way.

No blocker and no high. Five things matter most:

- **An edit lapses whenever its finding is absent from the file as read, before the file is linted (F13-1, medium).** An empty or half-written review file closes every pending edit for good.
- **A lapse inside a review's own export is invisible in the UI (F13-2, medium).** This is the main re-review path.
- **W-3 is only half closed (F13-5, medium).** A new review exports first and can then end before it records a run, which leaves the old run resumable over a changed file.
- **`tests_for` finds nothing on any indexed head until IDX-2, and says "no indexed test reaches it" (M3-1, medium).** Without an index it would have matched by name.
- **Three `CodeIntel` lists are still cut without a flag (F15-2, M3-2, low).** `overrides` of a method with 1,200 overrides lists 1,000 with `truncated: false`.

## Fix verification

| Review | ID | Verdict | Evidence |
|---|---|---|---|
| M2b | W-1 | fixed | `LinterProbeTest` (6), `ExportGateTest.aReviewRunsWithTheEditsPendingWhileTheLinterRejectsTheHumanPass`, `anExportJobEndsNeedsAttentionWhileTheLinterRejectsTheHumanPass`, `HumanPassGateApiTest`, `HumanPassGateWiringTest`. The probe against the real linter is a `skill` test I could not run. Gaps in F13-4 |
| M2b | X-1 | fixed | `MergeStatusTest` (4): fixed and removed is `FIXED`, voided and raised again is `OPEN`, `REGRESSED` kept, a draft stays |
| M2b | W-2 | fixed, new defects | `StaleEditTest` (4), `ExportGateTest.aLapsedEditIsNamedInTheOutcome`. Lapses too eagerly (F13-1) and silently in a review (F13-2) |
| M2b | W-3 | partly fixed | `ExportGateTest.anExportJobIsRefusedWhileAReviewOfThePrCanBeResumed`, `EditsApiTest.aReviewThatCanStillBeResumedHoldsTheExport`. The export inside a new review and the resume itself are not covered (F13-5) |
| M2b | E-1 | fixed | `FieldEditorTest` (3 new: fence kept, unindented continuation, marker inside a fence), `ExportBackupTest` (3) |
| M2b | E-2 | fixed | `HumanAnchorTest.anAddedFindingKeepsItsStatedAnchorThroughTheNextMerge`. Fails without `merged_where`: the recording service would be asked to derive `301-W4` |
| M2b | E-3 | fixed | `EditChecksTest.anIdOnlyADraftHasIsNotAKnownId` |
| M2b | E-4 | partly fixed | `EditChecksTest.aValueWithAMiddleDotIsRefusedAsItWouldNotReadBack`. A `·` the agent wrote still splits the value (F13-8) |
| M2b | E-5 | fixed, one gap | `ExportCrashTest` (2). The recovery is skipped when the pending set changed since the crash (F13-3) |
| M2b | E-6 | fixed, side effect | `EditChecksTest.anAgentsDispositionNeverReplacesTheReviewersRowOfTheSameJob`. The guard is wider than the void it protects (F13-6) |
| M2b | E-7 | fixed by a rule | `modules/findings/README.md` says a human pass keeps the verdict, with the reason. DESIGN §7.8 is not amended |
| M2b | N12-1 | fixed | `ReviewLeftoversTest.aReviewCancelledWhileQueuedDiscardsItsLiveDrafts`, `aReviewWhosePromotedFileWasNotMergedKeepsItsDraftsForTheReMerge`, `RunDirectoryCleanupWiringTest`. `ExportBeforeReview.abandoned` forwards, by reading |
| M2b | N12-2 | fixed | `ReviewLeftoversTest.theStartUpSweepsTheRunRootOfEachRunItMarksInterrupted`, `aSweepThatFailsDoesNotStopTheStartUp`, `theRealSweepRunsOnARunRootThatIsGone` |
| M2b | N12-3 | partly fixed | `SeverityChangeTest` (4). A newer row of the line's own day still loses, and `aRowOfTheDayTheLineWasWrittenDoesNotBeatIt` pins it (F13-7) |
| M2b | N12-4 | fixed | `RemoveFindingTest.aLastFieldThatWrapsOntoAnUnindentedLineGoesWhole`, `textWrittenAfterTheFindingPastABlankLineStays` |
| M2a | F11-2 | fixed | `SubmissionSinkContract.aDraftAnotherJobAlsoSubmittedStaysUntilThatJobDiscardsItToo`, `aJobThatSubmitsAgainAfterItsDiscardHoldsItsDraftsAgain`, on the fake and on SQLite |
| wave 4 | F9-3 | fixed | `ReviewRemergeTest` (5): recorded before the write, cleared on a refusal, cleared at start when the file is as read, superseded once |
| M2b | A-1 | fixed | `EditsApiTest.aBodyOrAnUnknownFieldIsRefusedAndNothingIsRecorded`, `AddFindingForm.test.tsx`, `FindingActions.test.tsx`, `fields.test.ts`. Contract fields required, `body` and boolean `accept` gone. One usability gap (F14-1) |
| M2b | W-1 app | fixed | `HumanPassGateApiTest.aLinterThatRefusesAHumanPassClosesEditsAndExportButNotUndo`, `useFeatures.test.tsx`, `PendingEditsBar.test.tsx` |
| M2b | W-3 API | fixed | `EditsApiTest.aReviewThatCanStillBeResumedHoldsTheExport`. The bar's advice cannot be followed (F13-5) |
| M2b | N12-1 wiring | fixed | `RunDirectoryCleanupWiringTest.anExpiredInterruptedReviewLosesItsRunDirectoryAndItsDrafts` |
| M2b | A-2 | fixed at the brief's minimum | `DiffHelpersTest.aDiffGitCannotGiveIsAProblemWithACodeAndIsNotAskedForAgainAtOnce`, `DiffWorkspace.test.tsx` ("says why when git cannot give the diff"). Such a PR still has no workspace |
| M2b | A-3 | fixed | `DiffHelpersTest.aFileIsFingerprintedOncePerCommit`, `PrHeadsTest` (2). Side effect in F14-2 |
| M2b | A-4 | fixed | `ReviewFileLintTest.aVerdictForBytesThatChangedMeanwhileIsNotKept`, `aNewLinterLintsAgain`, `theLinterVersionIsTheScriptsHash` |
| M2a | U3-1 | fixed | `LightDiff.test.tsx` (3), `DiffWorkspace.test.tsx` ("unmounts a file far from the viewport and keeps its height", "keeps the focused file mounted"). No browser run |
| M2a | U3-2 | fixed, by reading | `main.tsx` no longer imports `monaco/setup`. `e2e/bundle.spec.ts` exists, Playwright not run |
| M2a | U3-3 | fixed | `workers.test.ts` (3). It tests the label map, not that the workers load |
| M2a | U3-5 | fixed | `DiffWorkspace.test.tsx` ("opens a file the user collapsed again when a new head arrives") |
| M2a | U6-1 | fixed | `PendingEditsBar.test.tsx` ("says what a refusal code means", "a 409 without a code is no lint failure", "keeps export possible") |
| M2a | U6-2 | fixed | `session.test.ts` ("any mutating call through the shared client retries the same way"), `client.test.ts`. `edits/session.ts` is deleted |
| M2a | U6-3 | fixed | `PendingEditsBar.test.tsx` ("keeps following an export a restart interrupted until it ends") |
| wave 4 | X4-2 | fixed | `ReplayLogsTest` (5), `JobsApiTest.theReplayLogsOfAJobRunAreServedAsText`, `ReplayMissesPanel.test.tsx` (3) |
| M2b | I-1 | fixed | `UnitFailureTest.anAnnotatedUnresolvedConstructorIsNamedFromItsNameNode`, `anAnnotatedParameterOfAnUnboundMethodIsErasedFromItsTypeNodes`, `aUnitWhoseExtractionThrowsBecomesANoteAndLeavesNoRows` |
| M2b | I-2 | fixed | `UnitFailureTest.aStackOverflowInOneUnitBecomesANote`, `aVeryLongCallChainNeverEscapesIndex`, `aStackOverflowInTheBindFailsTheRunWithItsReason` |
| M2b | I-3 | fixed | `InheritanceTest.anInheritedMethodOverridesTheInterfaceMethodItImplements`, `onlyTheNearestInterfaceDeclarationAndOnlyInheritedImplementationsCount` |
| M2b | I-4 | fixed | `InheritanceTest.anAnonymousClassCallsTheSuperclassConstructorAsDeclared` |
| M2b | I-5 | fixed | `UnitFailureTest.aTypeDeclaredInTwoFilesKeepsTheFirstAndNotesTheSecond` |
| M2b | I-6 | fixed | `IndexStoreTest.pruneNeverTouchesACommitThatIsIndexing`, `readyAndFailedTolerateARowDeletedUnderThem`, `rowIdsAreNeverReused` |
| M2b | I-7 | fixed | `SourceExportTest.failsWhenTheListingHasNoJavaFilesRatherThanExportingAnEmptyTree`, `JavaIndexerTest.failsATreeWithoutJavaFilesSoItNeverReadsAsAnIndexWithNoCallers` |
| M2b | I-8 | fixed | `IndexStoreTest.aReindexReplacesTheReadyCommitOnlyWhenItIsReady`, `aFailedReindexOfAGoodCommitKeepsItsFactsThroughTheIndexer`. Readers are not atomic against the swap (F15-1) |
| M2b | I-9 | fixed | `ClasspathBuilderTest` (4 new: one link per sha, caps, hash suffix) |
| M2b | I-10 | fixed, one part unverified | `MinispringIndexTest` compares ids exactly, plus `compilesAsTheCompilationSectionSays` and `everyExampleOfExpectedJsonIsWhereItSays`. `heapPeakBytes` Javadoc corrected. The netspring heap assertion was not run |
| M2b | G-1 | fixed | `SuperCallTest` (4), `InheritanceTest.superCallsAreMarkedAsStaticallyBound` |
| M2b | G-2 | fixed | `WorkBoundsTest.aCallerCapBoundsTheCallsMadeToTheFacts`, `aNodeCapBoundsThePathSearch` (under 30 `CodeFacts` calls for 2,000 callers) |
| M2b | G-3 | partly fixed | `WorkBoundsTest` (truncated callers, paths, clamped depth). `references`, `callees` and `overrides` are still cut silently (F15-2) |
| M2b | G-4 | fixed | `DiffStabilityTest.insertingALambdaAddsOnlyItsOwnEdges`, `insertingAnAnonymousClassAddsOnlyItsOwnEdges` |
| M2b | G-5 | fixed for a symbol, capped otherwise | `DiffStabilityTest.aSymbolDiffReadsOnlyThatSymbolsEdgesAndItsLambdas`, `aDiffOverItsLimitIsCutAndSaysSo`. The whole-commit diff still reads everything (F15-3) |
| M2b | G-6 | fixed | `LambdaTest.calleesListLambdasAndTheMethodsOfAnonymousClassesButNotWhatTheyCall` |
| M2b | G-7 | fixed | `WorkBoundsTest.entryPointsAreReadOncePerReadyCommit`, `aChangedStatusReloadsTheEntryPoints` |
| M2b | G-8 | fixed | `modules/graph/README.md` names `GraphCodeIntelContractTest.java`, which exists |
| M2b | G-9 | fixed | `DiffStabilityTest.aCommitThatIsNotReadyIsNamedRatherThanReadAsNoChange`, `NavToolsTest.aGraphDiffWhoseCommitWentNotReadyIsAnError` |
| IDX-1, GRF-1 requests | fakes and contract | fixed | `CodeFactsContract.handlesMethodReferences` source line, `NavigationTest.theDeclarationAroundHonoursTheColumnOnASharedLine`, `anUnknownSymbolIsAbsentRatherThanNull` |

"Fails without the fix" is judged from the assertions. I ran no mutation, since I could not edit.

Not assigned in this wave and still open: F7-3, N12-5, N12-6, N12-7, N12-8, U3-4, F11-3, and the first F11-1 path (a new review started in place of a resume: nothing discards the old run's drafts until the 30-day cleanup, `discardDrafts` has three callers and none on review start).

## New findings

### FIX-13 - findings, export, review

**What holds:**
- A lint failure, a conflict and an undone edit still write nothing. The attempt row, the backup and the store are ordered so that a refused promotion rolls the store back and removes the backup.
- I found no way for a backup or the start-up sweep to touch the wrong file. A backup name carries the job's ULID, a linked `.skeptic-backups` is refused, and pruning matches `<stem>.` only. The sweep reads run roots from `review_run`.
- `finding_submission.finding_key` is `NOT NULL`, so the new `NOT IN` in `discardDrafts` cannot go null.

**F13-1 - medium - an edit lapses because its finding is absent from the file as read, before the file is linted**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExporterImpl.java:118-124`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExportPass.java:113-141`
- **Defect:** the lapse needs no log row that closes the finding, runs before `lintAsItIs`, and is committed whatever follows.
- **Scenario:**
  - The review file is empty or cut short when the export reads it (a manual skill run or an editor writing it, a failed run) → every pending edit is `REPLACED` with "no longer in the Findings section", the result is `NothingPending` and the linter is never called. The file is whole again a second later and the edits are gone.
  - The file is cut before `301-W2` → the result is `ReadOnly`, yet the edits of `301-W2` and `301-S1` are already closed. DESIGN §7.8 and `ExportResult` both say a read-only file leaves the edits pending.
- **Fix:** lint the file as it is first, and lapse nothing when it fails. Lapse only when the log's newest row for the id is a closing disposition.
- **Confirmed:** by running (empty file, file cut after `## Findings`, file cut before `301-W2`).

**F13-2 - medium - a lapse in a review's own export is not shown anywhere the user looks**
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/export/ExportBeforeReview.java:142-148`, `modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/JobsController.java:266-271`
- **Defect:** the lapse is named only in the review job's `export-outcome` event. `JobDetail.outcome` is the latest `*-outcome` event, which for a review is `review-outcome`. The bar follows only export jobs it started, and no API serves `pending_edit.closed_reason`.
- **Scenario:** the user voids `301-W2` during a re-review that fixes it, then starts the next review → the edit is closed by that review's export → the pending count drops by one with no message. With F13-1 the same happens to edits that should not have lapsed.
- **Fix:** serve closed edits with their reason on the finding (or a `lapsedEdits` list per PR), and keep the export outcome in the review's outcome.
- **Confirmed:** by reading.

**F13-3 - low - the crash recovery is skipped when the pending set changed, and the edits are written twice**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExporterImpl.java:304-313`
- **Defect:** `complete` gives up unless every edit of the attempt is still pending, and the attempt is then `ABANDONED` although its file is on disk.
- **Scenario:** an export adds a finding and changes a severity, the process dies after the rename. Both edits still show as pending, so the user changes the severity again → the next export writes the added finding a second time as `301-W5` beside `301-W4`, and logs the severity twice.
- **Fix:** when the staged hash is on disk, mark the attempt's edits that are still pending as exported and export only the rest. Never abandon an attempt whose hash matches.
- **Confirmed:** by running.

**F13-4 - low - the linter probe runs on request threads, hides why it rejected, and its key is narrower than what it measures**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/HumanPassProbe.java:113-129`, `modules/app/src/main/java/dev/joao/skeptic/app/api/findings/FindingsApiConfig.java:62-76`, `modules/app/src/main/java/dev/joao/skeptic/app/api/MetaController.java:30-35`
- **Defect and scenarios:**
  - `UNKNOWN` is not cached and `humanPass()` is synchronised. While the linter times out (30 s per run), every `GET /api/meta` and every edit request waits its turn behind a new probe. Confirmed by reading.
  - A `REJECTED` answer becomes the fixed sentence "your skill needs the SKL-2 change". The lint errors in `detail` never reach the API or the UI, so a rejection for any other reason is misreported. Confirmed by reading.
  - The cache key is the bytes of `review_lint.py` alone, and the probe lints as skill version 2026-01-01. If the linter imports another file of the skill, or gates rules by version, the answer is stale or wrong until a restart. Suspicion: I may not read the skill.
  - An `ACCEPTED` answer covers the entry kind only. The `Severity` line and the other things an export writes are proved only by the `skill` tests. Suspicion.
- **Fix:** probe off the request thread, keep `UNKNOWN` for a minute, pass the detail through the gate, and key on the hash of the skill directory.

**F13-5 - medium - a new review exports before it knows it can run, and a resume never checks the file**
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/export/ExportBeforeReview.java:94-97`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/review/ResumableReviews.java:63-75`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/review/ReviewHandler.java:551-622`, `frontend/src/features/edits/PendingEditsBar.tsx:46`
- **Defect:** the refusal says "start a new one, which exports the edits first". That export runs before the review's own checks. A review that then ends before `runs.start` leaves no run, so the old run is still the PR's latest and still resumable, now over a changed file. `resume` compares only the run's own copy of `previous.md`, never the file on disk.
- **Scenario:** review A ends `BUDGET_EXCEEDED`. The export job is refused `REVIEW_RESUMABLE`. The user starts review B with the PR cap spent → B's export writes the edit into the file → B ends `NO_BUDGET` with no `review_run` row → `ResumableReviews.of(pr)` still answers A. Once the cap allows, A resumes, spends, and ends `PROMOTION_CONFLICT`. The same holds for `NO_RECORDING`, `PREFLIGHT_NOT_PASSED` and the other endings before `runs.start`, and for a resume of A from the Jobs screen after B succeeded.
- **Also:** the bar says "finish or cancel it first". A stopped job cannot be cancelled (`JobQueueImpl` cancels only `QUEUED` and `RUNNING`), so the only ways on are a resume or a new paid review.
- **Fix:** in `resume`, compare the file on disk with `previousSha256` before `claude` starts and end `FAILED` without spend. Export only after the review's prepare checks pass. Give the user a way to dismiss a stopped review.
- **Confirmed:** by running up to "still resumable" (export job refused, B exported and ended `NO_BUDGET`, no run row, A still resumable). The conflict on resume is by reading.

**F13-6 - low - the E-6 guard rejects the agent's disposition for every id the export touched, not only a void**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/SqliteFindings.java:242-253`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExporterImpl.java:364-374`
- **Defect:** the export stores a `human` disposition row for a text edit and a severity change too (as `OPEN`). The guard checks `by = 'human'` only.
- **Scenario:** the user retitles `301-W1`, the review's export writes it, the review finds it fixed → `submit_disposition(301-W1, Fixed)` is rejected with "decided by the reviewer... Carry it forward". The agent is told to keep a fixed finding open, and the merged disposition row stays `OPEN` by `human` while the file says Fixed.
- **Fix:** guard only rows whose disposition closes the finding, or store no disposition row for an edit that decides none.
- **Confirmed:** by reading.

**F13-7 - low - a newer log row of the same day as the `Severity` line still loses**
- **Where:** `modules/reviewfile/src/main/java/dev/joao/skeptic/reviewfile/internal/ReviewFileViewBuilder.java:122`
- **Scenario:** a review's export sets `301-W1` to Blocker, and the review that follows in the same job logs `Severity changed from Blocker to Warning` and leaves the line → the view says `BLOCKER`. Dated a day later, the same row gives `WARNING`. Export and review share a day by construction, so this is the usual shape of N12-3.
- **Fix:** order by entry position. Entries are newest first, so a row above the entry that wrote the line is newer.
- **Confirmed:** by running both dates.

**F13-8 - low - a text edit of a value that already holds a `·` keeps the old tail**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/FieldEditor.java:95-98`
- **Scenario:** the agent wrote `**What:** Entries stay · even after a config push.` The user sets `What` to `Entries are never evicted.` → the file says `**What:** Entries are never evicted. · even after a config push.`
- **Fix:** cut at `·` only when a field marker follows it, as the M2b review offered.
- **Confirmed:** by running.

Notes:
- The start-up sweep now also meets N12-8 at each start: an app the user opened on the run root after the run began is killed. Documented as the case left.
- A superseded run (`PROMOTED_FILE_CHANGED`) keeps its `INTERRUPTED` status, so it still counts as resumable for the export gate until a new review or the cleanup.

### FIX-14 - app and frontend

**What holds:**
- No mutating endpoint was added and `SessionTokenFilter` is unchanged. The only new mapping is `GET /api/jobs/{id}/replay-misses`.
- The client retries a 403 once, through plain `fetch`, so a second 403 is the answer and there is no loop. A failed token request rejects the call.
- Outcomes, lapse reasons, refusal reasons, the gate's text and the replay logs are text nodes. No `dangerouslySetInnerHTML` in feature code.
- `ReplayLogs` refuses links on the way down, caps bytes and records, and skips lines that are not records.

**F14-1 - low - the edit form needs all five fields before it sends a one-field edit**
- **Where:** `frontend/src/features/edits/FindingActions.tsx:178-181`, `frontend/src/features/edits/fields.ts:41-50`, `:67-79`
- **Defect:** `problems()` requires every field, and `fieldsOf` reads only `- **Field:** value` lines. The API takes any one field.
- **Scenario:** a finding whose block has no `Rule` line, or writes a field as `* **What:**` → Save stays disabled until the user invents the missing values, which the export then adds as new lines.
- **Fix:** in edit mode, validate only the fields that changed.
- **Confirmed:** by reading.

**F14-2 - low - a fingerprint read during a git failure is kept as `missing`**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/diff/Fingerprints.java:56-78`
- **Scenario:** `git cat-file` times out once under load → `missing` is cached for that (commit, path) → a viewed file shows as not viewed, and a mark made now stores `head:missing`, until the entry is evicted or the app restarts.
- **Fix:** do not cache `missing`.
- **Confirmed:** by reading.

### FIX-15 - index and graph

**What holds:**
- A re-index is swapped in by one transaction, `prune` skips `INDEXING` rows, and a writer whose row is gone only drops its rows.
- `searchCallers`, `searchPaths` and `graphDiff` set `truncated` on every cut I could construct, a clamped depth included.
- Fallback ids come from name nodes. One bad unit costs that unit.

**F15-1 - low - a query is several statements with no snapshot, so a swap or a prune in between reads as empty**
- **Where:** `modules/index/src/main/java/dev/joao/skeptic/index/SqliteCodeFacts.java:197-206`, `:263-268`, `modules/index/src/main/java/dev/joao/skeptic/index/IndexStore.java:100-111`, `:198-214`
- **Defect:** each read resolves the `READY` run id, then looks up the name, then queries, in separate autocommit statements. A caller search is hundreds of them.
- **Scenario:** a re-index of a commit under review becomes `READY` (or `prune` deletes a commit) mid-query → the old run's rows are gone → `referencesTo` answers an empty list, a search returns its first levels only, and a whole-commit diff sees part of one side. The status is `READY` before and after, so nothing flags it.
- **Fix:** run each `CodeIntel` query in one read transaction, or return the run id with results and compare.
- **Confirmed:** by reading. Rare today: it needs a manual re-index or a prune of a commit in use.

**F15-2 - low - `references`, `callees` and `overrides` are cut at `maxResults` with no flag**
- **Where:** `modules/graph/src/main/java/dev/joao/skeptic/graph/GraphCodeIntel.java:93-97`, `:112-119`, `:140-148`
- **Scenario:** a method with 1,200 overrides → 1,000 returned as if complete. G-3 added the flag to callers, paths and the diff only.
- **Fix:** result records with `truncated` for the three, as `CallerResult` has.
- **Confirmed:** by running, through the MCP tools (M3-2).

**F15-3 - low - a whole-commit graph diff reads every reference of both commits on each call**
- **Where:** `modules/graph/src/main/java/dev/joao/skeptic/graph/internal/diff/EdgeDiff.java:121-129`
- **Scenario:** `call_graph_diff()` without a symbol streams both reference tables (every kind, filtered in Java) into a map of up to 2,000,000 edges, then keeps 1,000. The agent can call it repeatedly, and a call that passes the 30 s tool timeout keeps running.
- **Fix:** filter kinds in SQL, and keep the last diff per (base, head).
- **Confirmed:** by reading. Sizes are estimates.

**F15-4 - low - skipped units are only text in the report**
- **Where:** `modules/index/src/main/java/dev/joao/skeptic/index/internal/extract/FactExtractor.java:120-126`, `modules/index/src/main/java/dev/joao/skeptic/index/JavaIndexer.java:171`
- **Scenario:** a `READY` commit with skipped files answers "no callers" for calls made from them. `IndexStatus` has no count, so the tools' empty-result reasons cannot say so.
- **Fix:** carry a skipped count in `IndexStatus` (a `core.code` change) and name it in the reasons.
- **Confirmed:** by reading.

### MCP-3 - navigation tools

**What holds:**
- The commit comes only from the token's `ReviewScope`. `side` picks base or head, the diff tools take both from the scope, and `NavScopingTest` (4) fails if a handler reads another commit or accepts a commit-like argument.
- Not indexed, indexing and failed are errors that say "This is not an empty result" (`IndexStateTest`). `call_graph_diff` re-checks after the diff.
- Output goes through the registry's budget, and each handler has its own caps.
- `NavSchemaConformanceTest` (5) validates every output. The output schemas have no enums and no `additionalProperties: false`, so it proves required fields and types. `NavToolsTest` asserts the values.

**M3-1 - medium - `tests_for` finds nothing on any indexed head, and says no test reaches the symbol**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/nav/TestsForHandler.java:121-123`, `:155-160`
- **Defect:** tests are the commit's `TEST` entry points. The index stores `MAIN` only until IDX-2 (M4), so the set is always empty. The handler does not tell an empty set from a real miss.
- **Scenario:** `x.FooTest#barWorks()` calls `x.Foo#bar()` on a `READY` head → `tests_for(symbol: x.Foo#bar())` answers `tests: []`, `byName: false`, "No indexed test reaches it within 4 calls". With no index the same call would have matched `FooTest.java` by name. The README lists this as open, but the tool is registered for reviews and its answer does not say so.
- **Fix:** when the commit has no `TEST` entry point, fall back to the name match (or treat methods annotated `@Test` as tests, the annotations are stored) and say which was used.
- **Confirmed:** by running.

**M3-2 - low - `callees` and `overrides` report a cut list as complete**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/nav/CalleesHandler.java:54-55`, `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/nav/OverridesHandler.java:79`
- **Scenario:** `overrides` of a method with 1,200 overrides → 1,000 listed, `truncated: false`, no note, at the default 64 KiB budget. `callees` of a method with 1,200 calls does the same once the budget is large enough for 1,000 sites (at 64 KiB the budget cuts first and sets the flag). The comment "CodeIntel lists every callee" is wrong.
- **Fix:** with F15-2. Until then, treat a list of exactly `maxResults` as cut.
- **Confirmed:** by running.

**M3-3 - low - the by-name fallback reads a failed file listing as "no tests"**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/nav/TestsForHandler.java:186`
- **Scenario:** head is not indexed and `git ls-tree` times out → `GitObjects.files` answers an empty list → `tests: []`, `byName: true`, `truncated: false`.
- **Fix:** answer `unavailable` when the listing has no `.java` file at all.
- **Confirmed:** by reading.

**M3-4 - low - `compile_errors` reads the first 5,000 errors of each commit before it filters by path**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/nav/CompileErrorsHandler.java:65-66`
- **Scenario:** a commit with more than 5,000 recorded errors (generators other than Immutables are not run) → a path late in the order answers an empty list. `truncated` is set, so it is not silent, but the tool cannot answer for that file.
- **Fix:** give `CompileErrorSource.errors` a path.
- **Confirmed:** by reading. The error count on netspring is unknown to me.

### Cross-cutting

**X-1 - low - the contract change log has no entry for this wave**
- **Where:** `docs/WORK.md:101-111` at `880c60a`
- **Defect:** the newest dated row is 2026-12-07. The wave changed `CodeIntel` (two new abstract methods), `GraphDiff`, `ReferenceKind.SUPER_CALL`, `SubmissionSink.discardDrafts`, the OpenAPI contract (`body` and the boolean `accept` removed, fields required, new codes, `Meta.editsBlocked`, `JobDetail.outcome`) and the outputs of twelve MCP tools.
- **Confirmed:** by reading.

**X-2 - low - the export operation's text still says a job that cannot write ends `FAILED`**
- **Where:** `contracts/openapi.yaml:387` at `880c60a`
- **Defect:** `ExportHandler` ends `NEEDS_ATTENTION` for `LINT_FAILED`, `CONFLICT`, `REVIEW_RESUMABLE` and `LINTER_REJECTS_HUMAN_PASS`. FIX-14 edited the paragraph and left the sentence.
- **Confirmed:** by reading.

**Conventions - hold.**
- Each commit touches only its brief's paths (checked per commit from the file lists, `bin/check-ownership` not run).
- New packages `mcp.nav` and `mcp.internal.nav` are `@NullMarked`. No `.internal` import crosses a module. ArchUnit passed in every module check.
- No process start outside `ProcessRunner`. Time through `Clock` in the new code. Spring annotations only in `app`. Jackson is `tools.jackson`, with `com.fasterxml.jackson.annotation` for annotations only.

Note: the README and the `export-skipped` events say pending edits reach a review "through its plan" when no export runs. I found nothing in `ai`, `analyse` or `mcp` that carries pending edits, and `plan` answers `not_available` until M4. Suspicion that they do not reach the agent today.

## Test counts observed

From `modules/<m>/build/test-results/test/*.xml`, all written by this review's runs on 9 December between 00:58 and 01:08.

| Module | Suites | Tests | Failures | Errors | Skipped | Note |
|---|---|---|---|---|---|---|
| core | 9 | 150 | 0 | 0 | 1 | |
| reviewfile | 14 | 152 | 0 | 0 | 0 | |
| findings | 25 | 253 | 0 | 0 | 0 | |
| graph | 11 | 109 | 0 | 0 | 0 | |
| index | 14 | 125 | 0 | 0 | 0 | |
| mcp | 34 | 414 | 0 | 0 | 0 | |
| workflows | 32 | 270 | 0 | 0 | 0 | 6 suites and 52 tests are WF-4's, after the scope |
| app | 66 | 440 | 0 | 0 | 0 | 2 suites and 8 tests are WF-4's. APP-4 landed during the run: its tests are not in it |
| ai | 27 | 271 | 0 | 0 | 0 | The hardened canary test passed |

Frontend: Vitest 22 files, 236 tests passed. Not rerun, older XML: `jobs` 107, `git` 133, `cli` 110, `store` 26, `analyse` 54, `overlay` 22 (8 December), the `skill` and `corpus` results (4 and 7 December).

## Not checked

- **The real linter.** `skillTest` is excluded and the skill sits under a path I may not read. Unverified: that the probe decides against the real `review_lint.py`, that exported files lint clean, and both suspicions in F13-4.
- **Playwright, lint and `bin/check`.** `e2e/bundle.spec.ts` (U3-2), the CSP check, `yarn lint`, `prettier`, `ts-lint` and the OpenAPI lint were not run. I ran Vitest directly, without regenerating the API types.
- **Netspring.** No `netspringTest`. The heap assertion of I-10 and the sizes behind F15-3 and M3-4 are unverified.
- **Mutations.** I could not edit, so "able to fail" rests on the assertions and on the scratch runs.
- **F13-2, F13-6, F14-1, F14-2, F15-1, F15-3, F15-4, M3-3, M3-4.** Traced in code, not reproduced.
- **The conflict at the end of F13-5.** It needs a second `claude` run on a resumed session. The states before it were run.
- **The app run against exactly `880c60a`.** The working tree was at master, and APP-4 was merged while `:app:test` ran. The test classes were compiled before that.
- **Live behaviour.** No `claude`, `gh` or network. The installed app and `~/.skeptic` were not touched.

## Verdict

- **FIX-13: sound with fixes.** The M2b items are closed and the tests can fail. Fix F13-1 and F13-2 before human edits are used on real files, and F13-5 before the resumable-review refusal is relied on.
- **FIX-14: sound with fixes.** The security side holds and every assigned item is closed. F14-1 and F14-2 are small.
- **FIX-15: sound with fixes.** The index and graph items are closed. F15-2 completes G-3, and F15-1 should be settled before re-indexing becomes routine.
- **MCP-3: sound with fixes.** Scoping, the index gate and the bounds hold. Fix M3-1 before the next review runs with the navigation tools, and M3-2 with F15-2.
- **Coordinator commits: sound.** The canary test now checks that the process died, and it can fail.
