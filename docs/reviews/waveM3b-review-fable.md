# Wave M3b review

Scope: `7886334^..75e009c` on `master` (the coordinator's X-1 fix, FIX-19, FIX-20, FIX-21 and the coordinator commits between them). Paths are relative to `/Users/joao.rodrigues/IdeaProjects/skeptic`. Line numbers are valid at HEAD `43a86aa`, whose code equals `75e009c`.

I read `CLAUDE.md`, the three briefs, the M3 review, DESIGN §5, §9 and §11-§14, IMPLEMENTATION §5 and §6.4-6.5, the module READMEs, the tracker and change log, both contracts, then the sources and tests the wave changed.

What I ran:
- **Baseline:** `CI=true ./gradlew --offline :<module>:check` in the repository, one at a time, for `core`, `store`, `cli`, `git`, `findings`, `jobs`, `index`, `graph`, `mcp`, `ai`, `workflows` and `app`. All green on the first run, at a load average of 20 to 50.
- **Frontend,** in a throwaway copy with `node_modules` linked to the repository's: `yarn test`, `lint`, `prettier`, `ts-lint`, `lint:openapi`, `check-csp`, `e2e`, and `node contracts/validate-mcp-schemas.js`. All exit 0.
- **Mutations** in throwaway copies: 65 small reversions of fixes, each run against the tests of its module. 61 were caught, 4 survived (N19-5, N20-9 twice, N21-5). Rows marked (M) below.
- **Scratch tests** in the copies, about 25: real-port app tests, tests on the app's real beans, Vitest cases and one Playwright spec. Each finding says which.
- The work ran as five parallel passes, one per package (FIX-20 in two halves) and one for the cross-cutting checks, through one queue so only one build ran at a time.

Nothing in the repository was edited, and `git status` is clean. Side effects, all in ignored paths: Gradle's `build/` output from the module checks, and Vitest and Vite cache files under `frontend/node_modules` (`.vitest-cache`, `.vite-temp`, `.vite/lock`), written through the linked `node_modules`. `~/.skeptic`, launchd and the installed app were not touched.

How findings are marked:
- **Confirmed by running** - a Gradle or Vitest run, a scratch test or a harness showed it.
- **Confirmed by reading** - traced in code, not executed.
- **Suspicion** - could not be proved either way.

New findings are numbered `N19-`, `N20-`, `N21-` per package, `NC-` for the coordinator's fix and `NX-` for cross-cutting, so they do not clash with the M3 review's IDs.

**No blocker and no high. Two mediums, both in corners. M2 and M3's code is ready for the exit checks once the app is reinstalled from HEAD.** What matters most:

- **X-1 is fixed, and its test can fail.** With the old catch-all mapping put back, 8 of the 9 real-port cases answer 500.
- **Every assigned item is fixed or partly fixed, none is unfixed.** Partly fixed: F16-1 through supersede, F16-4's first corner, APP4-6, F18-1, WF4-2, X-2, UI4-2, F17-3 and the UI's handling of the 503.
- **A draft kept for the user's edit is overwritten by the next review's finding of the same id (N19-1, medium).** The accept or retitle then sits on a finding the user never saw.
- **One review can hold all four index read connections, and then even a file read fails and the code screen drops the file it had loaded (NX-1, medium).** The read pool equals one job's share of tool calls.
- **The installed app predates the wave.** The process I saw in `ps` (`~/.skeptic/app/skeptic.jar`) started on 8 December at 22:48, before the first commit in scope. Reinstall before either exit check.
- **Expect in the M3 comparison:** a caret just after a name answers "no symbol here" (N20-5), and Monaco's own "Go to Definition" menu entry still says "No definition found" (N21-1).

## Fix verification

| ID | Verdict | Evidence |
|---|---|---|
| X-1 (M3 review) | fixed | `modules/app/.../api/SpaFallbackController.java:19` forwards `/prs/**`, `/jobs`, `/jobs/**` and `/code/**` only. `SpaFallbackLiveTest`, 9 cases on a real port (M: old mapping back, 8 of 9 answer 500). My scratch on a real port: `/unknown` and a missing asset are 404, the forwarded page carries the CSP header, POST and PUT without the token are 403. Residue in NC-1 |
| F16-1, dismiss | fixed | `modules/findings/.../SqliteFindings.java:206`. `OtherJobsDraftsTest.aDraftWithAPendingEditOutlivesItsJobsDiscard`, `ReviewLeftoversTest.aDismissedReviewKeepsTheDraftTheUserAccepted` (M, both) |
| F16-1, supersede | partly fixed | `ReviewLeftoversTest.aNewReviewStartedInPlaceOfAResumeKeepsTheDraftTheUserAccepted` (M). The row is kept, what the user accepted is not: N19-1, N19-2 |
| F16-2, with F9-3's crash case | fixed | `modules/jobs/.../JobQueueImpl.java:408-411`. `DismissJobTest.theRowACrashLeftRunningIsSettledBeforeTheQueueStartsAndNotInterruptedByIt` (M), `aRunningRowIsNotSettledOnceTheQueueRuns`, app `InterruptedReviewResumeTest.theStartUpSettlesTheJobACrashLeftRunning` (M) |
| F16-3 | fixed | `modules/findings/.../export/ExportPass.java:140-145`. `StaleEditTest.anEditOfAnIdALintingFileNamesNowhereLapsesAndTheRestIsExported` (M). README updated |
| F16-4, recover before the empty check | partly fixed | Exporter: `ExporterImpl.java:110`, `ExportCrashTest.anAttemptIsCompletedEvenWhenEveryEditOfItWasUndoneAndNothingElseIsPending` (M). No caller in the app reaches the exporter with nothing pending: N19-3 |
| F16-4, abandon only with the previous hash | fixed | `ExporterImpl.java:389-406`. `ExportCrashTest.anAttemptPromotedThenChangedOnDiskIsCompletedAndItsAddIsNotWrittenTwice` (M) |
| F16-4, new ids in the attempt row | fixed | V9 `new_ids`. `ExportCrashTest.theIdsAnAttemptGaveAreStoredAsItGaveThemWhenAnEarlierAddWasUndoneSince` (M) |
| F16-5, kept `UNKNOWN` | fixed | `HumanPassProbe.java:181-186`. `LinterProbeTest.aJobsWaitProbesAgainRatherThanTakeAKeptUnknown` (M) |
| F16-5, an `Error` in the probe | fixed | `anErrorInTheProbeStillAnswersItsWaitersAndTheNextWaitProbesAgain` (M) |
| F16-5, a rejected executor | fixed | `aRejectedExecutorNeverRunsTheProbeOnTheCallersThread` (M) |
| WF4-1 | fixed | `JobQueueImpl.java:614`, `:629-633`, `IndexHandler.java:128-130`. `BackgroundIndexTest.anExportEnqueuedAfterTenIndexJobsRunsBeforeThemWhileTheFirstIndexRuns` (M for one at a time), `IndexChildJvmTest.aSecondIndexBesideTheFirstEndsAtOnceRatherThanHoldAWorker`. The order itself is untested: N19-5 |
| WF4-3 | fixed | `MasterTips`, V010, wired in `IndexWiring.java:269-279`. `MasterTipsTest.theNextNightlyKeepsThePreviousNightlysTipNotTheMergeBasesIndexedSince`, `whenGitFailsTheNightlySkipsMasterAndKeepsTheTipsItRecorded` (M, both), `IndexWiringTest.masterTipsAreKeptInTheAppsDatabase` (M). Corner in N19-4 |
| WF4-4, bounded keep-set | fixed | `IndexPrunerTest.anOpenPrKeepsTheCommitsOfItsLatestThreeSnapshotsOnly`, `aPrNotSyncedForThirtyDaysOfOtherSyncsCountsAsClosed` (M) |
| WF4-4, failed commit not retried | fixed | `IndexSchedulerTest.aCommitWhoseLatestRunFailedIsNotEnqueuedAgain` (M). Side effect in NX-3 |
| WF4-4, review without a head | fixed | `IndexPrunerTest.aReviewWithoutAHeadKeepsItsPrsLatestSnapshot` (M) |
| `ReportJson` carries `skippedUnits` and `run` | fixed | `IndexLauncherTest.theReportJsonCarriesTheSkippedUnitsAndTheRun` (M) |
| APP4-1 | fixed | Pool: `ReadersTest`, `ReadPoolTest.aReadAnswersWhileAnotherQueryHoldsItsSnapshot`, `CodeWiringTest.aHoverAnswersWhileALongSearchHoldsASnapshot` (M: pool of one). Busy: `ReadPoolTest.aReadThatFindsEveryConnectionBusyIsIndexBusy`, `CodeIntelApiTest.aBusyIndexIsA503ThatSaysTryAgain`, `NavSnapshotTest.anIndexWhoseReadersAreAllBusyIsIndexBusyNotAnEmptyResult` (M, each). Interrupt: `QueryCostTest`, three tests (M). Residue in NX-1, N20-1, N20-2 |
| APP4-2 | fixed | `CodeIntelContract.withoutTestEntryPointsAnnotatedTestMethodsAreTheTests` (M), `CodeIntelApiTest.entryPathsReachAnnotatedTestsAndSayWhereTestsCameFrom`, `NavSnapshotTest.pathsSayWhenTheIndexRecordsOnlyMainEntryPoints` (M). The only-`MAIN` note has no app test: N20-9. Side effect in N20-4 |
| UI4-1, code side | fixed | `CodeController.java:86`. `CodeIntelApiTest.aFileCarriesItsCommitsIndexState` (M). Side effect in NX-1 |
| APP4-3 | fixed | `CodeIntelApiTest.aUsedButUndeclaredSymbolIsKnownOnEveryEndpoint` (M). The MCP `callees`, `overrides` and `paths_to_entry_points` still answer `unknown_symbol` there. The brief named REST only |
| APP4-4 | fixed | `CodeIntelApiTest.aGraphDiffOfAnUnknownSymbolIsNotFound`, `theIndexStateAndTheSearchAreOneRead` (M, both) |
| APP4-5 | fixed | `GraphCodeIntel.java:152-160`. `NavigationTest.besideAReferenceInABodyThereIsNoDefinition` and three more (M). Edge in N20-5 |
| APP4-6 | partly fixed | Off works: `McpNavigationWiringTest.theNavigationFlagOffServesNoNavigationTool`, `theMcpPortsBeanCarriesTheFlag` (M). With the flag absent, the default, the tools are served and the addendum does not name them: NX-2 |
| F18-1 | partly fixed | Eight of nine tools: `NavSnapshotTest.theGateAndTheQueryReadOneSnapshot`, `theQueriesReadTheSnapshotsFacts` (M). `compile_errors` reads on a second connection: N20-1 |
| F18-2 | fixed | `NavSnapshotTest.aJavaFileWithNoIndexedSymbolHasItsTestsMatchedByNameWithTheSkippedCount` (M) |
| F18-3 | fixed | `UnitFailureTest.aFileWhoseTypeAnotherFileDeclaredCountsAsSkipped`, `NavSnapshotTest.listsThatAreNotEmptyNameTheFilesTheIndexSkipped` (M) |
| F18-4 | fixed | `QueryCostTest.referencesAreReadOnePastTheLimitNotAll`, `parallelFirstCallsOfAWholeCommitDiffComputeItOnce` (M). The `LIMIT` bounds rows returned, not rows sorted |
| WF4-2 | partly fixed | The pipe is drained: `StartedProcessOutputTest`, three tests (M). The log is deleted with the job directory, so it is still lost: N20-7 |
| WF4-5 | fixed | `DailyTaskTest.aWallClockTaskRunsAtItsTimeAndOnceOnWakingAfterASleptDueTime` and two more. The nightly bean is unpinned: N20-9 |
| X-2 (M3 review) | partly fixed | Platform threads: `StartedProcessOutputTest.pipesAreReadOnPlatformThreads`, `CatFileBatchTest.theStderrDrainRunsOnAPlatformThread` (M). The harnesses still leave their git readers, two readers are still virtual: N20-8 |
| `IndexStore.ready` checks `INDEXING` | fixed | `IndexStoreTest.aRunFailedWhileItIndexedIsNeverMarkedReady` (M) |
| `skeptic.index.*` bound and checked | fixed | In `IndexWiring.IndexProperties`, not `SkepticProperties` as the brief and `modules/app/README.md:31` say. `CodeWiringTest.aMistypedIndexPropertyStopsTheStart`. Residue in N20-6 |
| Contract tests | fixed | `CodeFactsContract` (4 new), `CodeIntelContract` (8 new), run against the fakes, SQLite and `GraphCodeIntel` |
| UI4-1, UI side | fixed | `CodeScreen.test.tsx` "says what the file's index state is, from the app's own field", "asks for the index state again rather than keeping the first answer" (M, both). The mocks send what `SourceFileJson` sends. New defect in NX-1 |
| UI4-2 | partly fixed | No reference or implementation provider any more. F12: `navigation.test.ts` "says why F12 has no definition" (M). Monaco's own menu entries are left: N21-1 |
| UI4-3 | fixed | `CodeEditor.test.tsx` "reveals the line on every navigation, even to the place it already shows" (M) |
| UI4-4 | fixed | `-prs.$number.test.tsx`: "keeps the PR page on the trail and in the history when F12 leaves it", "pushes a trail click from the PR page", "follows the cursor into the symbol panel only once it rests" (M, each) |
| UI4-5 | fixed | `DiffWorkspace.test.tsx` "links a file to the code screen at the head, with the merge-base to compare with", `CompareEditor.test.tsx`, e2e `code-smoke.spec.ts`. See N21-8 |
| F17-1 | fixed | `useFeatures.test.tsx` "asks again while the linter is being probed" (M), `HumanPassGateApiTest.metaSaysWhileTheLinterIsBeingProbed`. Gaps in N21-5, N21-6 |
| F17-2 | fixed | `EditsApiTest.aStoppedReviewIsDismissedAndTheExportRuns`, `PendingEditsBar.test.tsx` "dismisses the review the refusal names, not the newest stopped one, and reloads the findings" (M, both) |
| F17-3 | partly fixed | `lapsed=true`, `closedAt` and the cap of 10 per finding are done and tested (M). Not limited in SQL: both endpoints read every closed edit of the PR and cut in Java (`FindingsController.java:75`, `:114`, `SqlitePendingEdits.java:348-355`) |
| F17-4 | fixed | `JobsControllerTest.aResumedReviewsOutcomeStillNamesItsExport` (M) |
| F14-2 residue | fixed | `DiffApiTest.aMarkGitCannotFingerprintIsRefusedNotStoredAsMissing` (M) |
| Smaller items of FIX-21 | fixed | Linter text cut at 2,000 (`HumanPassGateWiringTest.aLongLinterAnswerIsCutInTheGateText`), no old `linterProbe(lint, script)` call left, README line fixed, `-prs.$number.test.tsx` mounts the route (6 tests), constructor ids as `#Type(...)`, `server-errors.ts` in all four specs |
| FIX-20 additions: `SourceFile.index`, `skippedUnits`, entry kinds, "no symbol here", the `INDEX_BUSY` label, index again | fixed | `SymbolPanel.test.tsx`, `CodeScreen.test.tsx`, `JobActions.test.tsx`, `labels.test.ts` (M for five of them). See N21-3, N21-4, NX-3 |
| FIX-20 additions: 503 `INDEX_BUSY` in the UI | partly fixed | Panel, hover and F12 say busy (M). The file read does not (NX-1), and a call hierarchy level has no "Try again" |

Not mutated: `AddendumGenerator` and the contract tests themselves (argued from the assertions).

## New findings

### Coordinator fix (X-1)

**What holds:** the fallback serves only client routes, assets are static resources, a missing asset or an unknown `/api` path is a 404, and the security headers are on the forwarded page.

**NC-1 - low - `/dev/monaco` is linked on every page and is a 404 on a reload**
- **Where:** `modules/app/.../api/SpaFallbackController.java:19`, `frontend/src/routes/__root.tsx:10`, `frontend/src/routes/dev/monaco.tsx:6`
- **Defect:** the frontend has a route the fallback does not forward.
- **Scenario:** click "Monaco Test" in the header, then reload, or open the URL directly → 404 JSON instead of the page.
- **Fix:** forward `/dev/**`, or take the link and the route out of the production build.
- **Confirmed:** by running. A scratch real-port test with the real context: `GET /dev/monaco` answers 404.

### FIX-19 - findings, jobs, workflows

**What holds:**
- **The start-up settle cannot take a live job.** It needs `!running && !closed` under the queue lock, has one caller, and runs before the queue starts.
- **"Named nowhere" gives the agent no new way to drop a human edit.** A lapse runs only after the file lints, is stored with its reason and job, and is shown. Drafts never lapse.
- **One index at a time holds across cancel and restart.** The claim reads `runningContexts` under the queue lock, which keeps a cancelled job until its handler returns.
- **Prune never touches an `INDEXING` run,** and a queued, running or stopped review keeps its commits.
- **V9 and V010 are safe on existing rows.**

**N19-1 - medium - a draft kept for its pending edit takes the next review's finding of the same id**
- **Where:** `modules/findings/.../SqliteFindings.java:123-153`, kept by `:206`. The next review runs without exporting at `modules/workflows/.../export/ExportBeforeReview.java:159-175`
- **Defect:** a submission reuses the row of any live draft with that file id, whichever job wrote it, so the fix keeps the row but not what the user accepted.
- **Scenario:** the first review of a PR stops `BUDGET_EXCEEDED` with drafts W1 to W3 and no review file. The user accepts W2. The export is refused, so they dismiss and start a new review. Its export is skipped (no review file), W1 and W3 go, W2 stays. The new session submits its own W2 → the kept row takes the new title, severity and anchors, with the accept still pending on it. The same with a retitle or a severity edit of a draft, with any file, since those are not exportable alone.
- **Fix:** a submission from another job must not reuse a live draft that has a pending edit. Give it a new row and let the kept draft give up the file id.
- **Confirmed:** by running for the overwrite. A scratch test in `ReviewLeftoversTest`: after `abandoned` and another job's `submitFinding` of the same id, the row reads the new title and severity with `ACCEPT` pending on it. The flow through a second review and its merge is by reading.

**N19-2 - low - a kept draft whose edit is undone after the dismiss stays for good**
- **Where:** `SqliteFindings.java:206`, `modules/findings/.../edits/SqlitePendingEdits.java:317-319`, `JobQueueImpl.java:396`
- **Defect:** undo closes the edit only, and `abandoned` runs once.
- **Scenario:** a review stops, the user accepts a draft, dismisses the review, then undoes the accept → the PR page lists a draft of a review that is gone. The README's "the next discard removes it" has no next discard.
- **Fix:** on undo of the last pending edit of a draft whose submissions are all discarded, delete the draft.
- **Confirmed:** by running, a scratch test in `ReviewLeftoversTest`.

**N19-3 - low - the recovery of an attempt with nothing pending cannot be reached from the app**
- **Where:** `modules/workflows/.../internal/export/PrExport.java:62-64`, `modules/app/.../api/findings/EditsController.java:196-199`, `ExportBeforeReview.java:157-170`
- **Defect:** all three callers answer "nothing pending" before the exporter runs.
- **Scenario:** an export dies after the rename, the user undoes its only edit → the attempt stays `STAGED` and the store keeps the old value while the file has the new one. By reading: a later review changes the same finding, then the next export with an edit completes the old attempt and stores its values over the review's.
- **Fix:** let `PrExport.run` and the review's start call a recovery entry of the exporter before the empty check.
- **Confirmed:** by running for the first part (scratch `ScratchStagedAttemptTest`: `STAGED` after the export job, `DONE` after a direct `Exporter.export`). The second part by reading.

**N19-4 - low - one failed nightly makes the next prune delete the last `READY` master index**
- **Where:** `modules/workflows/.../index/IndexScheduler.java:141`, `IndexPruner.java:179`
- **Defect:** tips are recorded when enqueued, not when indexed.
- **Scenario:** Monday indexes T1. Tuesday records T2 and its index fails, which is not retried. Wednesday records T3 and keeps T3 and T2 → T1, the only ready master index, is pruned.
- **Fix:** keep the latest two recorded tips that are `READY`, plus the tip being indexed.
- **Confirmed:** by running, a scratch test in `MasterTipsTest`. Nothing in M3 reads master's index.

**N19-5 - low, test gap - "claimed last" is not tested**
- **Where:** `JobQueueImpl.java:614`, `modules/jobs/src/test/.../BackgroundIndexTest.java:74`
- **Defect:** with the `ORDER BY CASE` removed, `BackgroundIndexTest` still passes, since one at a time alone frees the worker.
- **Scenario the order is for:** both workers busy, an index queued before an export, one worker frees → the export must go first.
- **Fix:** add that test.
- **Confirmed:** by running. The mutant survived, and a scratch test of that scenario fails on the mutant and passes on the real code.

**Smaller:**
- `modules/core/.../finding/SubmissionSink.java:38-48` still promises a discard removes the job's live drafts. `InMemoryFindings` and `SubmissionSinkContract` do not know the pending-edit exception.
- `HumanPassProbe.java:200-208` catches only `RejectedExecutionException` around `execute`. Any other exception from an executor leaves the key "being probed". Suspicion: the app's executor does not throw.
- `export_attempt.staged` keeps a copy of the review file per attempt, and attempts are never pruned.

### FIX-20 - index, graph, navigation tools, code API, processes

**What holds:**
- **Pinned commits only.** Every code endpoint resolves `sha` through `CodeController.pinned` before any read, `base` of `graph-diff` too, and FIX-20 added no parameter that names a commit.
- **A snapshot is always rolled back,** also on an exception or an interrupt, and REST and eight tools use one connection per request.
- **Busy is never empty.** The exception is thrown only at acquisition, and the 503 body is fixed text.
- **The index child still dies with its job and the app.** The stdin halt and the tree kill are unchanged, and the new drain thread is a daemon that ends with the stream.
- **Tools read only the commits of `ReviewScope`.**

**N20-1 - low - `compile_errors` takes a second read connection inside its snapshot, and a full pool reads as `internal_error`**
- **Where:** `modules/mcp/.../nav/NavTools.java:97-98`, `modules/mcp/.../internal/nav/CompileErrorsHandler.java:69-70`, `modules/app/.../wiring/CodeWiring.java:43-46`
- **Defect:** the fix wrapped the handler in a snapshot, which holds one reader, and the errors are then read through a raw pool that does not report busy.
- **Scenario:** three long searches hold three readers and the agent calls `compile_errors` → it holds the fourth and waits for a fifth → after 2 s `internal_error: The same call will likely fail again`. Four overlapping `compile_errors` calls fail together. With `skeptic.index.readers=1` every call fails.
- **Fix:** read compile errors through the snapshot's connection. Until then wrap the store's data source as `SqliteCodeFacts` does.
- **Confirmed:** by running, twice. On the app's real beans with the default pool, four parallel calls: all four `internal_error` after about 2,000 ms in three rounds of five. With one reader: `internal_error` after about 400 ms while `callers` answered in 13 ms.

**N20-2 - low - long searches are not bounded in time**
- **Where:** `modules/graph/.../internal/diff/EdgeDiff.java:138-141`, `GraphCodeIntel.java:278`, `modules/mcp/.../internal/nav/TestsForHandler.java:158-162`, `modules/graph/.../internal/query/Interrupts.java:13-17`, `frontend/src/features/code/components/SymbolPanel.tsx:398`
- **Defect:** there is an interrupt check and no deadline, only the MCP runner interrupts, and the check misses three places.
- **Scenarios:**
  - `call_graph_diff` passes the 30 s call timeout while reading head → the agent gets `timeout`, the thread reads on to the end with its connection and slot.
  - A REST search is never interrupted, also when the browser dropped the request. The panel's Tests section, open by default, starts an `/entry-paths` search for every symbol the cursor rests on.
- **Fix:** a deadline beside the interrupt check, ending in `truncated`. Count edges offered, not distinct edges, for the check.
- **Confirmed:** by running for the diff (2 × 1,000,000 synthetic edges: interrupted at 25 % it stopped in 5 ms, at 75 % it ran on for 1.45 s). A synthetic fan-in of 97,656 methods took 8.4 s for `searchPaths` at depth 8. The rest by reading.

**N20-3 - low - tests found by annotation can push the `main` path out of a cut list**
- **Where:** `modules/graph/.../internal/paths/EntryPaths.java:49-50`, `GraphCodeIntel.java:370-377`
- **Defect:** annotated tests join the entry points as equals, and paths are cut shortest first.
- **Scenario:** a symbol reached by more than 1,000 `@Test` methods → the list is 1,000 tests, the one `main` path is gone.
- **Fix:** cut per kind, or keep recorded entry points ahead of tests by annotation.
- **Confirmed:** by running with a small limit.

**N20-4 - low - a caret just after a name is on nothing**
- **Where:** `GraphCodeIntel.java:158-160`, `modules/index/.../SqliteCodeFacts.java:208-210`, `frontend/src/features/code/providers.ts:91`
- **Defect:** name and reference ranges end exclusive, and the provider sends Monaco's caret column as it is. Before APP4-5 this fell to the enclosing method, now it is "no symbol here".
- **Scenario:** double-click `helper`, which leaves the caret after the name, press F12 → no symbol. IntelliJ takes that position as on the name.
- **Fix:** send the start of `model.getWordAtPosition(position)`, or accept `column == endColumn` when nothing starts there.
- **Confirmed:** by reading. `NavigationTest.onADeclarationsNameTheDefinitionIsTheDeclaration` pins the column after the name as empty. Monaco's column was not run in a browser.

**N20-5 - low - `skeptic.index.enabled=on`, `yes` or `1` binds as true and still leaves the job off**
- **Where:** `modules/app/.../wiring/IndexWiring.java:227` against `:98`
- **Defect:** the property binds as a boolean, the job's condition still compares the string with `true`.
- **Scenario:** `enabled: on` → the app starts with no index handler, scheduler or nightly, and logs nothing.
- **Fix:** `@ConditionalOnBooleanProperty`, or register the job from the bound properties.
- **Confirmed:** by running, a scratch test on the real context.

**N20-6 - low - `index.log` is deleted with the job directory**
- **Where:** `modules/workflows/.../index/ChildJvmIndexer.java:75`, `IndexHandler.java:136-138`
- **Defect:** the log exists only while the child runs, and its cap is the default 1 GiB.
- **Scenario:** an index fails or times out → the reason carries 4,096 bytes of stderr, the child's stdout is gone.
- **Fix:** keep the log on failure, or write it under the data directory with a bounded count and a cap of a few MiB.
- **Confirmed:** by reading. Four tests assert the directory is gone.

**N20-7 - low - X-2's other half is open**
- **Where:** `modules/workflows/src/test/.../review/ReviewHarness.java:473-475`, `.../export/ExportHarness.java:444-446`, `ChildJvmIndexer.java:80`, `modules/git/.../RealGitObjects.java:412`
- **Defect:** both harnesses close their database only, and two pipe readers are still virtual threads.
- **Scenario:** a `workflows` test run leaves two to four `git cat-file` children per harness. The M3 stall cannot recur the same way, since platform threads pin no carrier.
- **Fix:** close the git readers in both `close()` methods, and use the platform factory for the two readers.
- **Confirmed:** by running for the harness (2 children and 2 drain threads alive 4 s after `close()`).

**N20-8 - low, test gap - two fixes rest on code no test pins**
- **Where:** `IndexWiring.java:300-303`, `modules/app/.../api/code/EmptyReasons.java:41-55`
- **Defect:** the nightly bean can go back to the fixed-rate delay, and the only-`MAIN` note can be dropped, with every test green.
- **Fix:** assert `nextDue()` on the nightly bean, and add an API case over an index that records only `MAIN`.
- **Confirmed:** by running, both mutations survived.

**Smaller:**
- `skeptic.index.nightly-at` is 03:00 UTC, since the `Clock` bean is `Clock.systemUTC()` (`CoreWiring.java:15-18`). `IndexWiring.java:63` says local time.
- `CodeProblems` and `WorkspaceProblems` both advise `api.code`, and the second inherits a handler for `Exception`. The 503 holds while `CodeProblems` is registered first, which is scan order today. `@Order` would pin it. Suspicion for the boot jar, the test context passes.
- `contracts/openapi.yaml`: `Problem.code` does not list `INDEX_BUSY`, and `Unavailable` declares no `Retry-After`. `contracts/mcp-tools.json:283` (`tests_for` does not name `index_busy`) and `:586` (`definition` still says "used or declared at a position").
- `CodeIntelController.referenced` pays the whole sort for `LIMIT 1` (168 ms against 0.04 ms for `EXISTS` on 400,000 synthetic references).
- `JdkProcessRunner.java:248-258` opens the file before `buildProcess`, so a `RuntimeException` there leaks the stream.

### FIX-21 - frontend, findings, edits, jobs, diff and meta API

**What holds:**
- **The session token.** The wave adds or changes no mutating mapping. Index again and dismiss go through `apiClient`, which adds the token.
- **`Problem.job`** is set by the app from `ResumableReviews` only, read as a string, sent as an encoded path parameter, and `/dismiss` wants a ULID of a stopped job.
- **`closed-edits?lapsed`:** `lapsed=maybe` is a 400, `limit` is checked, rows are the PR's own.
- **No HTML sink.** The new texts are text nodes. Hovers stay `isTrusted: false, supportHtml: false`. The editor note is a plain string.
- **Monaco is out of the entry bundle.** My e2e build: entry 609 kB, Monaco in a lazy 3.3 MB chunk, `bundle.spec.ts` passed.
- **No retry storm.** A busy answer is never retried by itself.

**N21-1 - low - Monaco's own "Go to Definition" stays in the menu and still says "No definition found"**
- **Where:** `frontend/src/features/code/monaco/navigation.ts:168-190`, `frontend/src/features/code/providers.ts:160-162`
- **Defect:** the two new actions have keys and no menu entry, and the provider Monaco's entry calls answers `[]`.
- **Scenario:** commit not indexed, right-click a name, "Go to Definition" → "No definition found". F12 at the same place says the commit is not indexed. The menu labels that entry with the key of "Implementations and overrides".
- **Fix:** give the two actions the menu entries and take Monaco's out.
- **Confirmed:** by running, a scratch Playwright spec on a mock build.

**N21-2 - low - the panel keeps saying "being indexed" after the notice over the editor cleared**
- **Where:** `frontend/src/features/code/api.ts:143-159`, `frontend/src/features/code/components/SymbolPanel.tsx:438-439`
- **Defect:** only the file is polled, and nothing invalidates the panel's queries when the state changes.
- **Scenario:** open a file while its head is `INDEXING`, click a name, wait for the index → the notice clears, the panel still says "is being indexed", also after a click on the same name.
- **Fix:** invalidate the `['code', ...]` queries of the commit when the file's index state changes.
- **Confirmed:** by running, a scratch Vitest case.

**N21-3 - low - the coverage notes show twice with the app's own answer, and the mocks still describe an index the app cannot produce**
- **Where:** `SymbolPanel.tsx:291` and `:303`, against `modules/app/.../api/code/CodeIntelController.java:246-252`. `frontend/src/mocks/code.ts:879-880`, `:727-734`
- **Defect:** with no path, `emptyReasons` already ends with the coverage notes and `coverageNotes` carries them again. The default mock answers `ENTRY_POINTS` with test and GraphQL entry points.
- **Scenario:** any symbol with no path on a real index until IDX-2 → each note twice under "Entry points".
- **Fix:** leave the notes out of `emptyReasons` in the app, and make the default mock a `MAIN`-only index.
- **Confirmed:** by running, a scratch Vitest case with the app's shape.

**N21-4 - low - "Index again" posts to an endpoint that takes an index job for any 40-hex commit**
- **Where:** `frontend/src/features/jobs/JobActions.tsx:63-74`, `modules/app/.../api/jobs/NewJobs.java:51-64`
- **Defect:** `head` is checked as 40 hex only, not as pinned, and nothing caps the queue. The endpoint is WF-4's, FIX-21 added its first UI caller.
- **Scenario:** a page that holds the token posts INDEX jobs for commits no PR pinned → each is a 202 and runs an export and a child JVM, one at a time. The code endpoints still refuse those commits.
- **Fix:** for `INDEX`, require a pinned head or one with an index run, and cap queued INDEX jobs.
- **Confirmed:** by running. Twelve posts for unpinned commits were all 202.

**N21-5 - low, test gap - nothing tests that the app's real gate says `editsProbing`**
- **Where:** `modules/app/.../api/findings/FindingsApiConfig.java:74-87`, `modules/app/src/test/.../HumanPassGateApiTest.java:63-79`
- **Defect:** `HumanPassGate.state()` has a default that never says unknown, and no test calls `state()` on the bean the app builds.
- **Scenario:** the bean goes back to the lambda it was → the app never sends `editsProbing` → F17-1 is back with every test green.
- **Fix:** build the gate with the bean method in `HumanPassGateWiringTest` and assert `state().unknown()`.
- **Confirmed:** by running, the mutation survived 53 tests.

**N21-6 - low - meta is asked every 3 s without end while the linter cannot be checked**
- **Where:** `frontend/src/features/flags/useFeatures.ts:5`, `:16-17`, `modules/app/.../api/MetaController.java:49`
- **Defect:** `editsProbing` is true for "being probed" and for "could not be checked", and the poll has no back-off.
- **Scenario:** `python3` or the skill's `scripts/` is missing → every open PR page asks `/api/meta` every 3 s for good, and each minute the asks start another probe.
- **Fix:** back off towards a minute, or poll only while a probe runs.
- **Confirmed:** by reading. My real-port scratch showed the test profile in that state.

**N21-7 - low, drift - the contract still says an INDEX job takes `{commit}`**
- **Where:** `contracts/openapi.yaml:1662`
- **Scenario:** `params: {commit: ...}` as documented → 202, then `FAILED: INVALID_PARAMS`.
- **Fix:** `INDEX: {reindex}`, and name `INDEX_BUSY` among the job error codes.
- **Confirmed:** by running.

**N21-8 - low - "View the file" is a plain link, and F12 from the diff carries no base**
- **Where:** `frontend/src/features/diff/components/FileDiffCard.tsx:126-131`, `frontend/src/routes/prs.$number.tsx:59-72`
- **Scenario:** PR page → "View the file" → a full page load, so the trail starts empty and its Back does not return to the PR. After F12 from the diff, "Compare with base" is not offered.
- **Fix:** navigate through the router with a trail entry, and give `toCode` the merge-base.
- **Confirmed:** by reading.

**Smaller:** F12 asks `/definition` twice, and if the second fails Monaco says "No definition found" after all. A busy call hierarchy level has no "Try again". Suspicion: a changed path git can never give as a blob (a submodule pointer) can no longer be marked viewed (`DiffController.java:213-223`).

### Cross-cutting

**NX-1 - medium - one review can hold every index read connection, and then a file read fails and the code screen drops the file it had loaded (FIX-20 with FIX-21)**
- **Where:** `modules/app/.../wiring/IndexWiring.java:77`, `modules/app/.../config/SkepticProperties.java:211-213`, `modules/mcp/.../nav/NavTools.java:113-125`, `GraphCodeIntel.java:270-278`, `modules/app/.../api/code/CodeController.java:86`, `frontend/src/features/code/components/CodeScreen.tsx:112-115`, `frontend/src/features/code/api.ts:143-150`
- **Defect:** four things add up.
  - The pool has 4 readers and one job may run 4 tool calls at once, each holding a reader for its whole call.
  - Callers waiting for another's whole-commit diff hold their reader while they wait, since the snapshot opens before the lock.
  - `/file` now reads the index state on that pool, so a file git could serve answers 503.
  - With the stale time gone the file is read again on every window focus, and `CodeScreen` looks at `isError` before `data`.
- **Scenario:** a review runs four long navigation calls. The user switches back to an open code screen → `/file` answers 503 after 2 s → the editor is replaced by "Could not load the file", with no busy text and no button, until the next focus. Hover and definition answer busy meanwhile, and the PR page's focused diff falls back to "Only the changed lines are available".
- **Fix:** more readers than `mcp.max-concurrent-calls`, or a share the tools cannot take. Let `/file` answer without the index state when the index is busy. Render from `data` whenever there is any. Take the diff's lock before the snapshot.
- **Confirmed:** by running, in halves. `CodeController.file` throws `IndexBusyException` on the real pool with its reader held, and answers 503 over MVC. Three scratch Vitest cases show the editor replaced after a failed refetch. Four parallel first calls of one diff left a status read busy after 402 ms. How often four calls each run past 2 s on netspring is not measured.

**NX-2 - low - with the flag absent, the default, the nine tools are served and the addendum does not name them (FIX-20 with FIX-19's file)**
- **Where:** `modules/app/.../wiring/McpWiring.java:108-110`, `ReviewWiring.java:316-325`, `modules/app/src/test/.../McpNavigationWiringTest.java:207-219`
- **Defect:** served means "not `false`", named means "is `true`", and the test loops over `true` and `false` only.
- **Scenario:** `features: {}` as `application.yaml:27` ships → `tools/list` has the nine tools → the addendum has neither "prefer these to grep" nor "busy is never an empty result".
- **Fix:** one predicate for both, and a test for the empty map.
- **Confirmed:** by running, a scratch test: `served=true named=false`. The user's own config was not read.

**NX-3 - low - a cancelled index leaves its commit `FAILED`, which nothing indexes again and the UI offers no way to (FIX-19 with FIX-21)**
- **Where:** `IndexHandler.java:203-206`, `IndexScheduler.java:160-164`, `frontend/src/features/jobs/JobActions.tsx:74`
- **Defect:** a cancel fails the run, a failed commit is skipped, and "Index again" shows only on a `FAILED` index job.
- **Scenario:** the user cancels a running index of a PR head → the job ends `CANCELLED` → every later sync and nightly skip the commit, with no log line → navigation on that head stays off until the next push or a hand-made `POST /api/jobs`.
- **Fix:** do not count a cancelled or interrupted run as failed in `enqueue`, log the skip, and offer the action on cancelled index jobs or on the code screen's failed state.
- **Confirmed:** by running for the backend (a scratch test in `IndexSchedulerTest`, and `IndexChildJvmTest.aCancelStopsTheChildMarksItsRunFailedAndReturns`). The UI condition by reading.

**NX-4 - low, suspicion - the nightly now runs on waking, beside the morning's index jobs, and a child it fails is no longer retried (FIX-20 with FIX-19)**
- **Where:** `modules/app/.../wiring/DailyTask.java:95-136`, `IndexScheduler.java:142`, `:160-164`
- **Scenario:** the laptop sleeps through 03:00. On waking the prune runs within five minutes, while the first syncs of the day index. A prune transaction longer than the 5 s busy timeout fails the child with `SQLITE_BUSY` → the run is `FAILED` → the head is never indexed again by itself. The M3 review's WF4-5 suspicion, with a heavier end.
- **Fix:** run the prune as a background job the queue serialises with the index, or do not count a busy failure as failed.
- **Confirmed:** no. Prune duration on netspring is not measured.

**NX-5 - low, drift**
- `INDEX_BUSY` now means two things: a job beside another index (FIX-19) and a busy read pool (FIX-20). The UI label (`frontend/src/features/jobs/labels.ts`) says such a commit is not indexed again by itself, but that ending leaves no run row, so it is.
- DESIGN §5.3, §12 and §13 do not name "index last and one at a time", the three snapshots, the 30 days, dismiss or `/closed-edits`. Carried from the M3 review's X-3.
- The three briefs still say `status: ready`. The tracker says done.

**The installed app.** The process I saw in `ps` started on Tuesday 8 December at 22:48:21. Every commit in scope is later. Nothing in this wave is in what runs.

**Conventions - hold.**
- Each FIX commit touches only its brief's `owns` paths, checked per commit against the brief as it stood at that commit.
- No `.internal` import crosses a module. Every main package has a `@NullMarked` `package-info.java`.
- Spring outside `app` is `spring-jdbc` and `spring-tx` only. Jackson is `tools.jackson`, with annotations from `com.fasterxml.jackson.annotation` as Jackson 3 has them.
- No process start outside `JdkProcessRunner`. Wall time through `Clock`.
- The change log has a row for each of the three packages.

## Test counts observed

From `modules/<m>/build/test-results/test/*.xml` in the repository.

| Module | Suites | Tests | Failures | Errors | Skipped | Written |
|---|---|---|---|---|---|---|
| core | 9 | 154 | 0 | 0 | 1 | 10 Dec 00:05, this review |
| store | 3 | 29 | 0 | 0 | 0 | 10 Dec 00:05, this review |
| cli | 9 | 114 | 0 | 0 | 0 | 10 Dec 00:05, this review |
| git | 12 | 134 | 0 | 0 | 0 | 10 Dec 00:06, this review |
| findings | 25 | 279 | 0 | 0 | 0 | 10 Dec 00:06, this review |
| jobs | 12 | 116 | 0 | 0 | 0 | 10 Dec 00:06, this review |
| index | 16 | 144 | 0 | 0 | 0 | 10 Dec 00:06, this review |
| graph | 15 | 141 | 0 | 0 | 0 | 10 Dec 00:06, this review |
| mcp | 37 | 439 | 0 | 0 | 0 | 10 Dec 00:07, this review |
| ai | 28 | 273 | 0 | 0 | 0 | 10 Dec 00:07, this review |
| workflows | 34 | 295 | 0 | 0 | 0 | 10 Dec 00:10, this review |
| app | 71 | 523 | 0 | 0 | 0 | 10 Dec 00:12, this review |
| analyse | 8 | 54 | 0 | 0 | 0 | 9 Dec 16:11, not rerun |
| overlay | 1 | 22 | 0 | 0 | 0 | 9 Dec 16:15, not rerun |
| reviewfile | 14 | 153 | 0 | 0 | 0 | 9 Dec 15:18, not rerun |

- **Frontend,** in the throwaway copy: Vitest 34 files, 382 tests passed. Playwright 8 passed with no retry: `bundle`, `code-smoke` (3), `csp` (3), `diff-smoke`.
- **Lint steps:** `yarn lint`, `prettier` and `ts-lint` exit 0. The OpenAPI lint is valid with 2 warnings older than the wave (no 4XX response on `/api/session` and `/api/meta`). `check-csp` and the MCP schema check pass.
- **Before my run** the repository's XML for `app` and `workflows` dated from 9 December 16:14 and 15:40, before the three FIX commits. The table is the first run of this code in this tree.
- No run timed out or needed a second try.

## Not checked

- **The installed app.** X-1 against it, the first real index through the new queue order, and the UI against real data. I may not touch it. After a reinstall, `curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:7779/` settles X-1.
- **The user's configuration.** Whether `~/.config/skeptic/application.yml` sets `skeptic.features.navigation` (NX-2).
- **Netspring.** No `netspringTest`. The durations behind NX-1, NX-4 and N20-2 are synthetic or unmeasured, as is how often `skippedUnits` is above 0. If always, the "may be incomplete" notice sits over every file.
- **The real linter and the skill directory.** No `skillTest`. That a re-review cannot drop an id rests on DESIGN §1.2 and `DocumentedRulesLint`.
- **N19-1 end to end** through a second review and its merge. The overwrite itself was run.
- **Parent death of a real index child,** as in the M3 review.
- **A browser on macOS.** The caret column of N20-4, peek definition and ⌘-click are by reading. The scratch Playwright run was Chromium with Ctrl labels.
- **Sleep and wake.** `DailyTask` on a sleeping laptop is argued from its test with a mutable clock.
- **The advice order in the boot jar** (FIX-20, smaller).
- **`bin/check` and `bin/check-ownership` as such.** I ran their parts one at a time, and checked ownership with my own script.
- **Live behaviour.** No `claude`, `gh` or network.

## Verdict

- **Coordinator fix for X-1: sound.** The fallback is right and its real-port test fails without it. NC-1 is cosmetic.
- **FIX-19: sound with fixes.** Every item is closed and its test fails without the fix, except F16-4's first corner, which the app cannot reach. Fix N19-1 before drafts of a stopped review are edited and a new review started in its place.
- **FIX-20: sound with fixes.** The pool, the busy answer, the pinned check and the child's lifecycle hold. Fix the sizing and `/file` halves of NX-1 before a review runs with the navigation tools while the UI is open, and N20-1 with them.
- **FIX-21: sound with fixes.** The token, the text sinks and the bundle hold, and 17 of 18 mutations were caught. Fix the screen half of NX-1. The rest is small.
- **Coordinator commits: sound.** Briefs, tracker and change log match the code.

**Is M2 and M3's code ready for the exit checks on the installed app? Yes, both, after a reinstall from HEAD.**

- **First:** run `ops/install.sh`, since the running app predates the wave, then check `/` answers 200.
- **M2 (corpus anchored, a human pass exports and lints, a manual review after it):** nothing found blocks it. Edits open a few seconds after a start, once the probe answers. Do not edit drafts of a stopped review and then start a new review (N19-1): resume it, or export first.
- **M3 (definition, callers and call hierarchy against IntelliJ):** nothing found blocks it. For a clean comparison:
  - Put the caret inside the name, not after it (N20-4), and use F12 or ⌘-click, not Monaco's menu entry (N21-1).
  - F12 on a local, a parameter or a keyword answers "no symbol here" by design (APP4-5).
  - Check the head is `READY` first. A head whose index failed or was cancelled is not indexed again by itself (NX-3): use "Index again" on the failed job.
  - Run it while no review uses the navigation tools (NX-1).

Scratch material (logs, mutation scripts, scratch tests, the throwaway copies) is in `/private/tmp/claude-502/-Users-joao-rodrigues-IdeaProjects-skeptic/c8015f0c-9059-4e46-a4da-0666e77dc0f3/scratchpad/m3b`.
