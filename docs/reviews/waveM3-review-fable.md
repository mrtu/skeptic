# Wave M3 review

Scope: `6e468cc^..64d5767` on `master` (WF-4, APP-4, UI-4, FIX-16, FIX-17, FIX-18 and the coordinator commits between them). Paths are relative to `/Users/joao.rodrigues/IdeaProjects/skeptic`. Line numbers are valid at `64d5767`.

I read `CLAUDE.md`, the six briefs, the M2c review, DESIGN §4, §5, §7.7-7.9 and §8-§14, IMPLEMENTATION §2-5 and §8, both spike reports, the module READMEs, the tracker and change log, both contracts, then the sources and tests the wave changed. Nothing in the repository was edited.

What I ran:
- `CI=true ./gradlew --offline :<module>:check`, one at a time, for `findings`, `reviewfile`, `jobs`, `workflows`, `index`, `graph`, `mcp`, `core` and `app`. All green. `workflows` needed a second run (X-2).
- Frontend: `yarn test` (Vitest) and the Playwright suite on a mock build. All passed.
- **Mutations** in a throwaway copy of the tree under the scratch directory: 23 small reversions of fixes, each run against its module's tests. All 23 were caught. Rows marked (M) below.
- **Scratch tests** in that copy: two appended to existing test classes, one new real-port app test. Plus three standalone harnesses against the compiled jars.

Master moved during the review: SKL-2 (`e0e621c`, 15:19) changed a fixture, a view JSON, three skill tests and docs, no main code. Runs after that included it. SKL-2 also makes human edits usable with the real linter, which raises the weight of F16-1.

How findings are marked:
- **Confirmed by running** - a Gradle run, a scratch test or a harness showed it.
- **Confirmed by reading** - traced in code, not executed.
- **Suspicion** - could not be proved either way.

No blocker and no high in the wave's own code. One older defect blocks the exit check. What matters most:

- **The app cannot serve its own UI (X-1, blocker for the exit check, from FND-1b).** With the real application context, `/`, `/index.html`, every asset and every client route answer 500 with a `StackOverflowError`.
- **The index "read pool" is one connection, and a query now holds it from start to end (APP4-1, medium).** A hover waits behind an agent's caller search, and fails after 30 s.
- **Dismissing a stopped review deletes a draft the user accepted, and leaves the accept pending for good (F16-1, medium).** The export bar now recommends the dismiss.
- **A waiting index job occupies a deterministic worker, at the sync's priority (WF4-1, medium).** After a few syncs, a one-second export waits minutes.
- **On a real index the UI says "No test reaches this symbol" for every symbol (APP4-2, medium).** M3-1 was fixed in the MCP tool only.
- **The code screen's not-indexed notice works only against the mock (UI4-1, medium),** and Monaco's own peek drops truncation and reads not-indexed as nothing found (UI4-2).

## Fix verification

| ID | Verdict | Evidence |
|---|---|---|
| F13-1 | fixed | `ExporterImpl.exportRead:153-174`, `ExportPass.lapsed:116-141`. `StaleEditTest`: the three cut-file scenarios, `aFileThatFailsTheLintAsItIsLapsesNothingEvenWhenTheLogClosesTheFinding`, `aFindingMissingFromALintingFileLapsesOnlyWhenItsNewestLogRowClosesIt`. (M) lapse before lint alone fails one, with the closing-row rule also removed all five fail. Side effect in F16-3 |
| F13-2 | fixed, gaps | Backend: `StaleEditTest.aPrsClosedEditsAreListedWithTheirReasonAndWhenNewestFirst`, `ExportAfterChecksTest.aLapseInTheReviewsOwnExportIsInTheReviewsOutcome` (M). API: `EditsApiTest.closedEditsAreServedWithTheReasonALapsedOneEnded`, `JobsControllerTest.aReviewsOutcomeCarriesItsExportBeforeItEnds`. UI: `PendingEditsBar.test.tsx`, `FindingActions.test.tsx`, `JobActions.test.tsx`. Gaps in F17-3 and F17-4 |
| F13-3 | fixed, corners | `ExportCrashTest.anEditChangedAfterTheCrashIsExportedOnTopOfTheCompletedAttemptAndNothingIsWrittenTwice`, `anAttemptWhoseEditWasUndoneAfterTheCrashIsStillCompletedNotAbandoned` (M, both). Corners in F16-4 |
| F13-4 | fixed, gaps | Findings: `LinterProbeTest.anUnknownAnswerIsKeptForAMinute` (M), `callersNeverWaitForTheLinterTheyGetTheLastAnswerOrUnknown`, `theAnswerIsKeyedOnEveryFileOfTheScriptsDirectory`, `aRejectionKeepsTheLintErrorsForTheGate`. App: `HumanPassGateWiringTest.theAppsProbeNeverMakesARequestWaitForTheLinter`, `aRejectionCarriesTheLintErrors`. UI: the detail is a text node. Gaps in F16-5, F17-1 |
| F13-5 | fixed, new defects | Resume: `ReviewReasonCodesTest.aResumeOverAReviewFileThatChangedOnDiskEndsFailedBeforeClaudeStarts`, `aResumeOfARunThatHadNoReviewFileEndsFailedWhenOneAppeared` (M). Export after the checks: `ExportAfterChecksTest` (M, five fail when the export runs first, `aReviewWithNoBudgetLeftExportsNothing` among them). Dismiss: `DismissJobTest` (M), `EditsApiTest.aStoppedReviewIsDismissedAndTheExportRuns`, `ApiSecurityTest`, `JobActions.test.tsx`, `PendingEditsBar.test.tsx`. New: F16-1, F17-2 |
| F13-6 | fixed | `EditChecksTest.anAgentDecidesAFindingTheReviewerOnlyRetitledOrReweighted` (M). The void guard test stays |
| F13-7 | fixed | `SeverityChangeTest.aRowAboveTheEntryThatWroteTheLineBeatsItOnTheSameDay` (M) |
| F13-8 | fixed | `FieldEditorTest.aMiddleDotInAValueIsNotAFieldSeparatorUnlessAFieldMarkerFollowsIt` (M). A human value with a `·` is still refused by `HumanText` |
| F11-1, first path | fixed as specified | `ReviewLeftoversTest.aNewReviewStartedInPlaceOfAResumeDiscardsTheStoppedRunsDrafts` (M). The discard has the hole in F16-1 |
| Superseded runs (M2c note) | fixed | `ReviewRemergeTest.aSupersededRunIsNoLongerResumableAndItsJobIsSettled`, `ExportGateTest.aRunWhosePromotedFileWasSupersededIsNotResumable` |
| F9-3, ended job's status | partly fixed | `DismissJobTest.anEndedJobsStatusIsSettledWithAnEvent`. The start-up settle is refused for the job a crash leaves (F16-2). `InterruptedReviewResumeTest.theStartUpSettlesTheJobOfARunWhosePromotedFileWasSuperseded` starts from a job row that already ended |
| F14-1 | fixed | `FindingActions.test.tsx` "saves a one-field edit of a block that lacks other fields, written with * bullets", `fields.test.ts` (2) |
| F14-2 | fixed, residue | `DiffHelpersTest.aFileGitCouldNotReadIsNotKeptAsMissing` (M). `DiffController.setViewed:200` still stores `head:missing` as the mark when git fails at that moment |
| F15-1 | fixed for one `CodeIntel` query | `SnapshotReadTest` swaps and prunes on another connection inside the snapshot (M, three fail without the transaction). `SnapshotTest` asserts one snapshot per query for nine queries. Cost in APP4-1, composition in APP4-4 and F18-1 |
| F15-2, M3-2 | fixed | `ResultLimitsTest` (M), `NavLimitsTest.calleesCutAtTheResultLimitSayTheyAreTruncated`, `overridesCutAtTheResultLimitSayTheyAreTruncated` (M), `CodeIntelApiTest` (three cut cases, one exact-limit case). Monaco's widgets drop the flag (UI4-2) |
| F15-3 | fixed | `DiffReadTest.theLastWholeCommitDiffOfAPairIsKept` (M), `SnapshotReadTest.referencesOfKindsAreFilteredByTheQuery`. The cache is checked against both commits' status, which carries the run id, inside the snapshot. I could not construct a stale hit |
| F15-4 | fixed as briefed, narrow | `UnitFailureTest.skippedUnitsAreCountedInTheReportAndTheStatus` (M), `NavLimitsTest.emptyCallersAndPathsNameTheFilesTheIndexSkipped`, `CodeIntelApiTest.emptyCallersAndPathsNameTheFilesTheIndexSkipped`. Gaps in F18-3 |
| M3-1 | fixed in the tool, not in the UI | `TestsForFallbackTest.withoutTestEntryPointsMethodsAnnotatedTestAreTheTests`, `anAnnotatedTestReachedOnlyThroughCallsIsFound` (M). The symbol panel and `/entry-paths` still have the defect (APP4-2) |
| M3-3 | fixed | `TestsForFallbackTest.aFileListingWithNoJavaFileIsUnavailableNotAnEmptyList` (M) |
| M3-4 | fixed | `NavLimitsTest.compileErrorsOfAFileAreReadByPathSoOtherFilesNeverCrowdThemOut` (M), `IndexStoreTest.compileErrorsOfOnePathAreReadByPath`. `CodeWiringTest.compileErrorsOfAPathAreReadByPath` would pass without the override too |
| X-1 (change log) | fixed | Three rows dated 2026-12-09 in `docs/WORK.md` |
| X-2 | fixed | `contracts/openapi.yaml:403-413` |
| UI-4 wiring (FIX-17) | partly fixed | The code is all there. `FocusedDiff.test.tsx` mocks `attachDiffNavigation`, and the F12 step in `e2e/diff-smoke.spec.ts` passed. No test mounts `routes/prs.$number.tsx`, so removing `TrailBar`, `SymbolPanel` or the add-finding handler fails nothing |
| FIX-18 leftovers (FIX-17) | fixed | The 500 is the one `providers.test.ts:173-175` injects on purpose in Vitest. I saw the same line in my Vitest run. `e2e/server-errors.ts` is wired into `diff-smoke` and `code-smoke`, not into `bundle.spec.ts` or `csp.test.ts` |

Not mutated: F13-2, the off-thread half of F13-4, F14-1, the settle, and the UI fixes. Those rest on the assertions.

## New findings

### WF-4 - the index job

**What holds:**
- **The child cannot outlive its job.** Every exit of `ChildJvmIndexer.run` ends in `terminate` or `stop`, and `terminateTree` covers javac. The child halts when its stdin closes, a pipe only the app holds. `failInterrupted` runs before the queue starts.
- **One index at a time,** so one `-Xmx4g` child at most. Jobs carry only the commit, so the queue keeps one per commit.
- **The export stays in its directory and runs nothing from the repository.** Paths are `RepoPath`s resolved under a fresh directory, only blobs are written, `Trees.delete` never follows links. javac runs with `-proc:only -processorpath <jar pinned by sha256>`, and argfile entries are quoted absolute paths.
- **The export directory is deleted on every path** (`IndexHandler.java:136`), and a re-queued job deletes what a crash left.
- **Prune never touches an `INDEXING` run.** The keep-set is a superset of what the nightly enqueues, so open PRs do not churn.
- **The acceptance tests can fail.** `IndexIntegrationTest`, `IndexChildJvmTest` and `IndexWiringMainTest` run a real `java` child.

**WF4-1 - medium - a waiting index job holds a deterministic worker, and index jobs take the sync's priority**
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/index/IndexHandler.java:127`, `:219-231`, `IndexScheduler.java:125`
- **Defect:** the second index job blocks inside `handle` on the run lock. Each sync enqueues two, so both deterministic workers are taken, one indexing and one waiting.
- **Scenario:** the user syncs five PRs, then clicks Export → ten `USER` index jobs sit ahead of the export and run one after another (about a minute each by S1, up to the 15 minute timeout) → the one-second export waits for nine of them. A later sync waits the same way.
- **Fix:** enqueue index jobs below user work, and let the queue cap `INDEX` at one running job instead of waiting inside a worker.
- **Confirmed:** by reading.

**WF4-2 - low - the child's stdout is never read, and `index.log` never exists**
- **Where:** `ChildJvmIndexer.java:72-78`, `modules/cli/src/main/java/dev/joao/skeptic/cli/internal/JdkProcessRunner.java:229-248`
- **Defect:** `stdoutToFile` is honoured only by `run`. With `start`, stdout is a pipe nobody drains.
- **Scenario:** a child that writes more than the pipe buffer to stdout blocks until the timeout → `INDEX_PROCESS_FAILED: ran longer than PT15M`. Today the child prints a few Flyway and Hikari lines, so it stays under. Its log is lost either way.
- **Fix:** drain stdout like stderr, or make `start` honour `stdoutFile`.
- **Confirmed:** by running. With the same spec, 1,000 bytes exit at once, 200,000 bytes never exit, and no file is written.

**WF4-3 - low - "the latest two indexed commits on master" are usually PR merge-bases**
- **Where:** `IndexPruner.java:117-135`
- **Scenario:** Monday's nightly indexes T1. Two PRs are synced that day. Tuesday's prune walks the indexed commits from the newest, takes the two merge-bases (both ancestors of the tip), and deletes T1 before T2 is queued. The class comment promises the opposite. A git timeout in `isAncestor` also reads as "not on master".
- **Fix:** remember the tips the nightly indexed, and skip the master part when git fails.
- **Confirmed:** by reading. Nothing in M3 reads master's index.

**WF4-4 - low - "open" is the state at the last sync, and a failed commit is retried without end**
- **Where:** `IndexPruner.java:89-95`, `IndexScheduler.java:146-168`
- **Scenarios:**
  - A PR merged on GitHub and not synced again stays open, and every head and merge-base of every snapshot it had is kept for good.
  - A head whose index times out, or a commit with no `.java` file, gets a new run after every sync and every night, with a new `FAILED` job each time.
  - A review enqueued without a head on a PR whose latest snapshot is closed keeps nothing itself (`:97-105`).
- **Fix:** bound the keep-set per PR, skip a commit whose latest run failed unless asked, fall back to the PR's latest snapshot for a job with no head.
- **Confirmed:** by reading. `index.db` size per netspring commit is not measured.

**WF4-5 - low - the nightly runs on the monotonic clock, not at 03:00**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/wiring/IndexWiring.java:220-224`, `DailyTask.java:52-53`
- **Scenario:** app started at 09:00, laptop asleep 22:00 to 08:00 → `scheduleAtFixedRate` does not count the sleep, so the prune and master index run at about 13:00, and later each day.
- **Suspicion that follows:** the prune (app) and a child's batches then write `index.db` at once with a 5 s busy timeout. A prune of one netspring commit that takes longer fails the child with `SQLITE_BUSY`.
- **Fix:** tick every few minutes and compare `Clock` with the next due time.
- **Confirmed:** by reading.

**Smaller:**
- `IndexStore.ready` (`modules/index/.../IndexStore.java:129-167`) does not check the run is still `INDEXING`. Only the stdin halt stops a child whose run was failed from marking it `READY`. That halt is tested with piped streams in one JVM, never by killing the parent of a real child.
- `ReportJson.java:28-47` drops `skippedUnits` and `run`, so the job's `index-report` event and stage payload always say 0 skipped.
- `skeptic.index.*` is read from `Environment`, not `SkepticProperties`, against the app README. A mistyped `enabled` silently turns the job off.
- Drift: §9.2 says 3 minutes, the default timeout is 15. §12's overlay commit is not kept (M4).

### APP-4 - code API, code beans, MCP wiring

**What holds:**
- **Pinned check on every endpoint,** `base` of `graph-diff` included (`CodeIntelController.java:232-233`). Pinned means head, merge-base or base tip of any snapshot ever synced. Only 40 lower-case hex is accepted. `refusesCommitsNoSyncedPrPinnedOnEveryEndpoint` runs all eight operations.
- **Not ready is never an empty list.** Each handler returns the state before any other read.
- **All nine mappings are GET.** Paths and symbols are SQL parameters only, bad input is a 400 problem.
- **Contract tests validate every response,** enums and required fields included.
- **REST and MCP share one `CodeIntel` and one `CodeFacts`.** `ReviewWiring.serverTools` and `tools/list` agree on 21 tools.

**APP4-1 - medium - the index read pool is one connection, held for a whole query, shared by the UI and the agent**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/wiring/IndexWiring.java:83`, `modules/store/src/main/java/dev/joao/skeptic/store/SqliteDataSources.java:37`, `modules/index/src/main/java/dev/joao/skeptic/index/SqliteCodeFacts.java:109-123`
- **Defect:** `reads` is `SqliteDataSources.open`, a Hikari pool of one with the default 30 s timeout. Since FIX-18 each `CodeIntel` query keeps that connection in its snapshot until it returns.
- **Scenario:** the agent calls `paths_to_entry_points` on a hot symbol or the first whole-commit `call_graph_diff` → every hover, definition and navigation tool waits → after 30 s REST answers a 500 the contract does not declare, and MCP `internal_error`. Up to eight tool calls queue on the one connection. `CodeWiring`'s "never makes a hover wait" holds for writes only.
- **Fix:** several read connections (WAL readers do not block each other), a short timeout mapped to a 503, and an interrupt check in the long searches.
- **Confirmed:** by running. With the pool as `IndexDatabase.open` builds it (`maximumPoolSize=1`, 30,000 ms), a second reader waits while a snapshot is open and throws `CannotGetJdbcConnectionException` after 30,010 ms.

**APP4-2 - medium - entry paths and tests on a real index say "none" without the real reason**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/code/EmptyReasons.java:21-33`, `frontend/src/features/code/components/SymbolPanel.tsx:246-256`, `modules/index/src/main/java/dev/joao/skeptic/index/internal/extract/UnitVisitors.java:10-12`
- **Defect:** the index stores `MAIN` entry points only until IDX-2. The panel's Tests section is `/entry-paths` results of kind `TEST`. FIX-18's annotation fallback lives in the MCP tool alone.
- **Scenario:** any symbol on a `READY` head → "No test reaches this symbol through the call graph". "Trace to entry points" on a GraphQL resolver → no paths, with reasons about reflection and wiring. The mock has `TEST` and `GRAPHQL_QUERY` entry points, so Vitest and Playwright show a state the app cannot produce.
- **Fix:** a reason when the commit has only `MAIN` entry points, and tests from annotations as `tests_for` does, or hide both sections until IDX-2.
- **Confirmed:** by reading.

**APP4-3 - low - a used but undeclared symbol is a 404 on three endpoints**
- **Where:** `CodeIntelController.java:174`, `:195`, `:217`
- **Scenario:** `/entry-paths?symbol=java.util.List%23size()` answers 404 "not declared or used". `/callers` for the same symbol answers 200 with `declared: false`. The same for `callees` and `overrides` of any library or generated type.
- **Fix:** known means declared or referenced.
- **Confirmed:** by reading.

**APP4-4 - low - status, result and `declared` are separate reads, and `graph-diff` of an unknown symbol reads as no change**
- **Where:** `CodeIntelController.java:143-161`, `:211-223`, `:234-235`
- **Scenarios:** a prune between the status read and the search gives a 404 "No symbol" instead of `NOT_INDEXED`. `graph-diff?symbol=a.Nope%23x()` answers empty lists where the other endpoints answer 404.
- **Fix:** let results carry the status they read. Do not wrap `intel.*` in `facts.snapshot` in the controller while the pool has one connection: it would wait for itself.
- **Confirmed:** by reading.

**APP4-5 - low - any position inside a body answers the enclosing declaration**
- **Where:** `modules/graph/src/main/java/dev/joao/skeptic/graph/GraphCodeIntel.java:101`, passed on unfiltered at `frontend/src/features/code/providers.ts:145-166`
- **Scenario:** F12 or hover on a local variable, a parameter or a keyword inside `run()` jumps to or shows `run()`. IntelliJ goes to the local, so this will show in the exit comparison.
- **Fix:** fall back to the declaration only inside its `namePosition`.
- **Confirmed:** by reading. It is GRF-1's documented rule, newly visible through the UI.

**APP4-6 - low, drift - the navigation tools ignore `skeptic.features.navigation`**
- **Where:** `McpWiring.java:171-177`, `modules/ai/.../AddendumGenerator.java:103-109`
- **Defect:** the nine tools are served whenever the code beans exist. The addendum names them only when the flag is on, and `features` defaults to `{}`. The flag cannot turn them off.
- **Confirmed:** by reading.

### UI-4 - code navigation in the UI

**What holds:**
- **No HTML sink.** No `dangerouslySetInnerHTML` or `innerHTML` in `frontend/src` outside `SafeMarkdown`. Javadoc, names, reasons, outcomes and the gate text are text nodes.
- **Hovers.** Every part is built with `isTrusted: false, supportHtml: false` (`providers.ts:114`). `markdown.ts` escapes all ASCII punctuation per line, and `codeBlock` uses a fence longer than any backtick run.
- **Links.** `codeHref` encodes per segment. The route refuses a sha that is not 40 hex and any `..`.
- **Monaco is out of the entry bundle.** `e2e/bundle.spec.ts` passed on a fresh build: entry 606 kB, Monaco in a lazy 3.3 MB chunk.
- **Panels** handle pending, error, not ready, empty with reasons, and truncated.
- **The trail** is in memory, 100 entries, and a visit after back drops the forward entries.

**UI4-1 - medium - the code screen's not-indexed notice depends on a field only the mock sends**
- **Where:** `frontend/src/features/code/components/CodeScreen.tsx:119-124`, `modules/app/src/main/java/dev/joao/skeptic/app/api/code/CodeController.java:46-48`, `frontend/src/mocks/code.ts:731`
- **Defect:** the notice shows on `file.data.indexed === false`. The app's `SourceFileJson` never sends `indexed` (the contract has it as optional, `contracts/openapi.yaml:1723`).
- **Scenario:** open `/code/<head>/<File.java>` on the app before the index ran → the file shows with no notice. `e2e/code-smoke.spec.ts:113` and `CodeScreen.test.tsx` pass because the mock sends the field.
- **Fix:** send the commit's `IndexState` with the file and render `IndexNotice`. Do not keep it with `staleTime: Infinity`.
- **Confirmed:** by reading.

**UI4-2 - medium - Monaco's own widgets drop truncation, cut at 20 files and read not-ready as nothing found**
- **Where:** `frontend/src/features/code/providers.ts:145-166`, `:205-231`, `:234-262`, `frontend/src/features/code/monaco/navigation.ts:68-70`, `:169-170`
- **Defect:** `provideReferences` and `provideImplementation` ignore `truncated`, drop locations beyond 20 other files, and answer `[]` when the state is not `READY` or the request failed. `provideDefinition` does the same.
- **Scenario:** ⌘F12 is bound to Monaco's implementation peek, and "Go to References" stays in the menu. A method overridden in 30 files → the peek lists 21 as if complete. On a commit that is not indexed, F12 says "No definition found".
- **Fix:** route these to the panel as "Find callers" is, or show a notice when the answer was cut or not ready.
- **Confirmed:** by reading. `providers.test.ts:168-176` pins the empty answers.

**UI4-3 - low - go to definition does nothing when the target is the place already in the URL**
- **Where:** `frontend/src/features/code/monaco/navigation.ts:71-84`, `components/CodeEditor.tsx:52-59`
- **Scenario:** at `#L15C21`, press F12 on a call of that method on line 30 of the same file → same URL, no reveal.
- **Fix:** reveal on every navigation, not only on a prop change.
- **Confirmed:** by reading.

**UI4-4 - low - the trail from the PR page loses the PR page, and its symbol panel follows every cursor move**
- **Where:** `frontend/src/routes/prs.$number.tsx:54-65`, `:190`, `frontend/src/features/diff/components/FocusedDiff.tsx:72`
- **Scenarios:** F12 in the PR diff → the trail has one entry and Back is disabled. A trail click on the PR page replaces the `/prs/N` history entry. Holding an arrow key sends one `/definition` per position, with none of the 250 ms rest the code screen has.
- **Confirmed:** by reading.

**UI4-5 - low - "Compare with base" cannot be reached, and misreports when it is**
- **Where:** `frontend/src/routes/code.$sha.$.tsx:15-16`, `frontend/src/features/code/components/CompareEditor.tsx:19-34`
- **Defect:** nothing writes `?base=`. With it, a 404 (also a renamed file) reads "does not exist at base, so all of it is new".
- **Confirmed:** by reading.

**Test gaps:** `navigation.test.ts` runs against a fake Monaco, so shortcut clashes are proved by reading only. No browser test hovers hostile Javadoc. The mock's constructor ids are `#<init>(...)` where the index writes `#Type(...)`.

### FIX-16 - findings, export, review, jobs

**What holds:**
- **An export is still all or nothing.** The attempt row is committed first, then one transaction marks, stores, backs up and promotes. A lapse is committed only after the file lints.
- **A review whose export ends `LINT_FAILED`, `CONFLICT` or `REFUSED`** has no token, run row or run directory.
- **`dismiss` and `settle`** are one conditional update plus the event in a transaction, under the queue lock, refused while a handler runs. A dismissed job is `CANCELLED`, so neither resume nor `ResumableReviews` offers it.
- **The probe never holds its lock while the linter runs.**

**F16-1 - medium - dismissing a stopped review deletes a draft the user accepted, and leaves the accept pending for ever**
- **Where:** `modules/jobs/src/main/java/dev/joao/skeptic/jobs/internal/JobQueueImpl.java:389`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/review/ReviewHandler.java:286-297`, `:443-455`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/SqliteFindings.java:191-216`
- **Defect:** `dismiss` calls `abandoned`, which calls `discardDrafts`. That deletes every `SUBMISSION` `DRAFT` row of the job with no look at `pending_edit`.
- **Scenario:** review A stops `BUDGET_EXCEEDED` with a draft showing. The user accepts it. Export is refused `REVIEW_RESUMABLE`, and the bar now offers Dismiss → the finding, its anchors and flow are deleted → the accept points at nothing → every export says `NOTHING_PENDING` with one edit waiting, until the user finds the undo. The same loss through `supersede` when the new review's export was skipped.
- **Fix:** in `discardDrafts` keep a draft that has a pending edit, or refuse the dismiss with that reason.
- **Confirmed:** by running. A scratch test in `ReviewLeftoversTest` (accept, then `abandoned`): the draft is gone and `pending(pr)` still holds the accept.

**F16-2 - low - the start-up settle is refused for exactly the job a crash leaves**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java:286-292`, `JobQueueImpl.java:394-403`
- **Defect:** `reviewStartUp` is a `SmartInitializingSingleton`, so it runs before `QueueLifecycle.start()`. The job is still `RUNNING`, which `settle` refuses. The refusal is logged at DEBUG.
- **Scenario:** the process is killed between promotion and merge → at start the file is merged and the run is `SUCCEEDED / MERGED_AT_START` → `settle` returns false → `recover()` sets the job `INTERRUPTED` → the Jobs screen offers Resume on a review that succeeded, and the resume ends `FAILED: ALREADY_RAN`.
- **Fix:** let `settle` take a `RUNNING` row before `start()`, or apply the decisions after `recover()`.
- **Confirmed:** by running. A scratch test in `DismissJobTest`: `settle` of a `RUNNING` row before `start()` is false, and the row is `INTERRUPTED` after it with no `settled` event.

**F16-3 - low - an edit of an id that is nowhere in a linting file refuses every export and review**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExportPass.java:135-139`, `:203-211`
- **Scenario:** the review file is replaced by a fresh initial review, `301-W4` is gone, the store keeps it `OPEN`, the user voids it → the export job ends `FAILED: REFUSED`, and each new review ends `EXPORT_REFUSED` before `claude`, until the edit is undone. Before FIX-16 it lapsed. The README still says one stale edit never blocks every later export.
- **Fix:** lapse when a linting file names the id nowhere. Refuse only when a row keeps it open.
- **Confirmed:** by reading.

**F16-4 - low - crash recovery still gives up or mis-stores in three corners**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/ExporterImpl.java:107-109`, `:330-335`, `:341-353`
- **Scenarios:**
  - Every edit of the crashed attempt is undone and nothing else is pending → `NothingPending` returns before `recover`, the attempt stays `STAGED`, and the store keeps the old value while the file has the new one.
  - The file changed again after the crash → the attempt is `ABANDONED` as "never promoted", and an added finding is written twice.
  - An add of the attempt that was undone since has no row, so a later add is stored under the id the file gave the undone one.
- **Fix:** recover before the empty check, abandon only when the file has the attempt's previous hash, store the new ids in the attempt row.
- **Confirmed:** by reading.

**F16-5 - low - probe gaps**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/export/HumanPassProbe.java:184-187`, `:196-200`, `:234-248`
- **Scenarios:**
  - `humanPass(wait)` returns a kept `UNKNOWN` at once. A review started within a minute of one failed probe skips its export and runs, paid, without the user's edits.
  - `run` catches `RuntimeException` only. An `Error` leaves the key at "being probed" until the scripts change.
  - A rejected executor makes the probe run on the caller's thread.
- **Fix:** with a positive wait, start or join a probe. Complete the future in a `finally`.
- **Confirmed:** by reading.

### FIX-17 - app and frontend

**What holds:**
- **The session token is default-deny by method.** Every POST, PUT, PATCH and DELETE needs it, except `/mcp` (own bearer) and `POST /api/session`. A new POST cannot slip through. `POST /api/jobs/{id}/dismiss` answers 403 without it.
- **No request waits on the probe.** No `humanPass(Duration)` and no old `linterProbe(lint, script)` call is left in `app/src/main`.
- **Closed edits JSON** carries reasons as strings, per finding, with no leak across PRs.
- **New labels and codes** are in the contract and in `labels.ts`.

**F17-1 - low - edits are reported off on the first request after every start, and nothing asks again**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/findings/FindingsApiConfig.java:57-77`, `frontend/src/features/flags/useFeatures.ts:5-7`
- **Scenario:** the app restarts, the user loads a PR page → `editsBlocked: "...being probed..., ask again shortly"` → the UI has no refetch, so edits stay hidden until the window regains focus. Visible now that SKL-2 is in.
- **Fix:** probe once at start-up, and refetch meta while it says probing.
- **Confirmed:** by reading. Failing closed is right.

**F17-2 - low - the bar dismisses the newest stopped review job, not the one the refusal names**
- **Where:** `frontend/src/features/edits/hooks.ts:218-233`, `modules/app/src/main/java/dev/joao/skeptic/app/api/findings/EditsController.java:184-191`
- **Scenario:** review A stops `BUDGET_EXCEEDED`, review B ends `NO_BUDGET` with no run → the export is refused for A → the button dismisses B and says the edits can be exported → refused again → a second click dismisses A. Only `['jobs']` is invalidated, so the PR page keeps listing the discarded drafts.
- **Fix:** carry the job id in the problem as a field, dismiss that id, invalidate the findings.
- **Confirmed:** by reading.

**F17-3 - low - closed edits are read whole, undated in the UI, and the bar's window can miss a lapse**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/findings/FindingsController.java:74-77`, `:94-105`, `frontend/src/features/edits/PendingEditsBar.tsx:80-96`
- **Scenario:** an export writes 50 edits and lapses one. The lapse sorts after them and is not in the 50 the bar reads. A lapse from last month is listed on every visit with no date. Every `GET /findings` embeds every closed edit ever.
- **Fix:** `LIMIT` in SQL, a `lapsed=true` filter, render `closedAt`.
- **Confirmed:** by reading.

**F17-4 - low - a resumed review's outcome no longer names its export**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/JobsController.java:123-126`
- **Scenario:** the export lapses an edit, the review stops `BUDGET_EXCEEDED`, the user resumes it, it succeeds → the newest `review-outcome` has no export part.
- **Confirmed:** by reading.

**Smaller:**
- The gate's text embeds the linter's raw output with no cap, in every `/api/meta` answer (`FindingsApiConfig.java:83-92`).
- `ReviewFileLint` still keys its verdict cache on `review_lint.py` alone, while the probe keys on all of `scripts/` (suspicion: I may not read the skill).
- `HumanPassGateWiringTest:47` still calls the old `linterProbe(lint, script)`, which the brief asked to remove, and `modules/findings/README.md` still says the app uses it.

### FIX-18 - index, graph, navigation tools

**What holds:**
- **`GraphCodeIntel` is the only caller of `snapshot`,** and every query reads status, entry points and facts through the handed view. No nested connection, no `ThreadLocal`.
- **Scoping is unchanged.** Commits come from `ReviewScope` only.
- **Output is bounded** in every changed handler, and agent input in messages is quoted and cut.
- **V3** is one `ADD COLUMN ... NOT NULL DEFAULT 0`. Runs from before it report 0 skipped until re-indexed.

The cost of the snapshot on the one-connection pool is APP4-1.

**F18-1 - low - the tools read around the snapshot, and `tests_for` not through one**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/nav/TestsForHandler.java:108-160`, `CallersHandler.java:42-51`, `CalleesHandler.java:37-44`
- **Scenario:** head is re-indexed while `tests_for` runs → `referencesTo` resolves the old run, the swap deletes its rows, the read answers empty → the tool falls to file names with "no @Test method reaches it". A prune between the gate and the query gives `unknown_symbol`. Only `call_graph_diff` re-checks.
- **Fix:** return the run read inside the snapshot with each result and compare it, or run a handler's body in one snapshot.
- **Confirmed:** by reading. Rare.

**F18-2 - low - `tests_for(path)` on a file with no indexed symbol answers empty, with no name match**
- **Where:** `TestsForHandler.java:128-137`
- **Scenario:** head is `READY` with one skipped file, `Service.java`. `ServiceTest.java` exists → `tests_for(path: ".../Service.java")` lists nothing and says the file declares no Java symbol.
- **Fix:** for a `.java` path with no symbols, fall to the name match and name the skipped count.
- **Confirmed:** by reading.

**F18-3 - low - the skipped count leaves out duplicate types and is named only on empty callers and paths**
- **Where:** `modules/index/src/main/java/dev/joao/skeptic/index/internal/extract/FactExtractor.java:122`, `:265-268`, `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/nav/Nav.java:170-196`
- **Scenarios:** a type skipped because another file declared its id loses its calls with `skippedUnits` 0. A file skipped at head but not at base makes `call_graph_diff` list its edges as removed, with no note. `IndexState` in the API has no count, so a list that is not empty but incomplete is not flagged.
- **Confirmed:** by reading.

**F18-4 - low - some limits bound the output, not the work**
- **Where:** `modules/graph/src/main/java/dev/joao/skeptic/graph/GraphCodeIntel.java:112-115`, `:164-176`, `:200-222`
- **Scenarios:** "Find references" on a `String` type use reads every such reference before it keeps 1,000. Parallel first calls of a whole-commit diff each build the map of up to 2,000,000 edges, since the cache is filled under the lock but computed outside it. All inside the snapshot of APP4-1.
- **Fix:** `LIMIT maxResults + 1` in SQL, one computation per cache key.
- **Confirmed:** by reading. Sizes on netspring unknown.

**Test gaps:** `CodeFactsContract` and `CodeIntelContract` were not extended for `snapshot`, `references(commit, kinds)` or the flags. No test runs `GraphCodeIntel` over `SqliteCodeFacts` with a swap mid-query, nor a snapshot on the app's pool.

### Cross-cutting

**X-1 - blocker for the exit check, not from this wave - the app's SPA fallback forwards to itself, so no page or asset is served**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/SpaFallbackController.java:15` (FND-1b, `8c0a447`)
- **Defect:** `/{path:^(?!api|mcp|static).*}/**` also matches `/index.html` and `/assets/*`. Controllers win over static resources, so the forward to `/index.html` reaches the same controller again.
- **Scenario:** `GET /`, `/index.html`, `/assets/x.js`, `/prs/1`, `/jobs` and `/code/<sha>/.../Foo.java` each answer 500 after a `StackOverflowError`. `/api/meta` answers 200. Vite's dev server and `e2e/server.mjs` do not go through Spring, and `SecurityHeadersFilterTest.securityHeadersOnSpaFallback` uses MockMvc, which records a forward without following it and accepts any status.
- **Why now:** M3's exit check needs the UI on the installed app, and UI-4 adds `/code/<sha>/<path>`, whose last segment has a dot. A "no dot" rule in the fix would break it.
- **Fix:** forward only the client routes (`/prs/**`, `/jobs/**`, `/code/**`...), never `/index.html` or a file that exists. Add a real-port test: HTML for `/`, `/prs/1` and `/code/<sha>/a/B.java`, JavaScript for an asset.
- **Confirmed:** by running, twice. A scratch `@SpringBootTest(RANDOM_PORT)` in the throwaway copy, with the real context and a `static/index.html` on the test classpath, got 500 on all six paths. A standalone Boot 4.1.1 app with the compiled controller did the same, and a control without the controller served them. Not checked against the installed app, which I may not touch: `curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:7779/` settles it.

**X-2 - low - under load the `workflows` test JVM stalled for good**
- **Where:** `modules/git/src/main/java/dev/joao/skeptic/git/internal/CatFileBatch.java:163-170`, `modules/cli/src/main/java/dev/joao/skeptic/cli/internal/JdkProcessRunner.java:92-93`, `:209-215`
- **Observed once,** at a load average near 350 with another build running: 31 review tests failed with "cannot run git", then the worker hung. The thread dump shows 58 `git cat-file --batch` children the tests never closed, each with a virtual thread blocked reading stderr and pinning its carrier, 58 carriers and none free, four virtual threads started and never mounted, and the test thread in `CappedReader.finish`, which has no bound when the process exits by itself. The caller was `ReviewHandler.markInterruptedRuns` → `RunLeftovers.sweep` → `lsof`.
- **Risk in the app:** low on this machine, since the app keeps a handful of such readers. The same sweep runs at start-up before the queue starts.
- **Fix:** read process pipes on platform threads or bound `finish`, and close git readers in the test harnesses.
- **Rerun:** `workflows` passed alone, 285 tests, in 3 minutes. The failures were load.

**X-3 - low - documents behind the code**
- DESIGN §5.5 and §13 do not name dismiss or `/closed-edits`. §11.1 says "any indexed commit", but master's nightly index is not pinned, so the API cannot open it.
- `contracts/openapi.yaml:1087` still describes the 404 as "or the commit is not indexed", which is now a 200.
- `modules/workflows/README.md` says the child stops if the app dies. That is tested with pipes only.

**Conventions - hold.**
- Each commit touches only its brief's paths (checked per commit against the brief as it stood at that commit).
- No `.internal` import crosses a module. Every package has a `@NullMarked` `package-info.java`, the two new ones included.
- Spring outside `app` is `spring-jdbc` and `spring-tx` classes only, as before. Jackson is `tools.jackson`.
- No process start outside `ProcessRunner`. Wall time through `Clock`. `System.nanoTime` is used for deadlines in `ChildJvmIndexer`, as the runner does.

## Test counts observed

From `modules/<m>/build/test-results/test/*.xml`.

| Module | Suites | Tests | Failures | Errors | Skipped | Written |
|---|---|---|---|---|---|---|
| core | 9 | 150 | 0 | 0 | 1 | 15:34, this review |
| reviewfile | 14 | 153 | 0 | 0 | 0 | 15:18, by another build. My run at 15:16 was green |
| findings | 25 | 269 | 0 | 0 | 0 | 15:15 |
| jobs | 11 | 113 | 0 | 0 | 0 | 15:16 |
| index | 15 | 134 | 0 | 0 | 0 | 15:34 |
| graph | 14 | 127 | 0 | 0 | 0 | 15:34 |
| mcp | 36 | 430 | 0 | 0 | 0 | 15:34 |
| workflows | 33 | 285 | 0 | 0 | 0 | 15:40, second run. First run: 247 completed, 31 failed, 1 skipped, then hung (X-2) |
| app | 70 | 488 | 0 | 0 | 0 | 15:36 |

- **Frontend:** Vitest 30 files, 351 tests passed. Playwright 7 passed with no retry: `bundle`, `code-smoke` (2), `csp` (3), `diff-smoke`.
- **Not rerun, older XML:** `ai` 271 (9 December 01:08), `git` 133, `cli` 110, `store` 26, `analyse` 54, `overlay` 22 (8 December). The wave did not touch them.
- **Skill tests** (`findings` 3, `reviewfile` 12, `workflows` 4) were written at 15:18 by another build, not by me.
- `frontend/dist` now holds the mock build from the Playwright run, as `bin/check` leaves it.

## Not checked

- **The installed app.** X-1, the index job's first real run through the app's wiring and `IndexMain`, and the UI against real data.
- **Netspring.** No `netspringTest`. Heap, time, `index.db` size per commit, prune duration, and the durations behind APP4-1, F18-4 and WF4-5 are estimates.
- **The real linter and the skill directory.** No `skillTest` of mine. Whether a lint run writes `__pycache__` into `scripts/` (one extra probe) is unknown.
- **Parent death of a real index child.** Only the piped-stream test exists.
- **`yarn lint`, `prettier`, `ts-lint`, the OpenAPI lint, `bin/check` and `bin/check-ownership`.** I checked ownership with my own script.
- **Hovers in a real Monaco** with hostile Javadoc, and shortcut clashes. Both by reading.
- **Not reproduced, traced only:** WF4-1, WF4-3 to WF4-5, APP4-2 to APP4-6, UI4-1 to UI4-5, F16-3 to F16-5, F17-1 to F17-4, F18-1 to F18-4.
- **Mutations** covered 23 reversions in `findings`, `reviewfile`, `jobs`, `workflows`, `index`, `graph`, `mcp` and one in `app`. None in the frontend.
- **Live behaviour.** No `claude`, `gh` or network. `~/.skeptic` and launchd were not touched.

## Verdict

- **WF-4: sound with fixes.** The child, the export and the prune are safe. Fix WF4-1 before index jobs share the pool with real use, and WF4-2 with it.
- **APP-4: sound with fixes.** Pinning, the index gate and the contract hold. Fix APP4-1 before a review runs with the navigation tools while the UI is open, and APP4-2 before entry paths are relied on.
- **UI-4: sound with fixes.** The security side holds and Monaco stays out of the entry bundle. Fix UI4-1 and UI4-2 so a commit that is not indexed never reads as nothing found.
- **FIX-16: sound with fixes.** Every assigned item is closed and its test fails without the fix. Fix F16-1 before the dismiss is used with edits pending, which SKL-2 now allows. F16-2 leaves the crash case of F9-3 open.
- **FIX-17: sound with fixes.** The token, the gate and the new endpoints hold. The findings are small.
- **FIX-18: sound with fixes.** The fixes are real and tested. The snapshot needs APP4-1's pool to be usable under load.
- **Coordinator commits: sound.** The change log is up to date.

**Is M3's code ready for its exit check on the installed app? Not yet.**
- Check X-1 first. If the installed app answers 500 on `/`, nothing in the UI can be compared with IntelliJ until the fallback is fixed.
- Then APP4-1, so the comparison does not time out behind its own queries, and UI4-1 with APP4-2, so an empty or missing answer is not misread.
- Expect APP4-5 to show in the comparison: F12 on a local goes to the enclosing method.
- The index, graph and tool core is sound. A check through the API or the MCP tools could start today.

Scratch material (thread dump, logs, mutation scripts, the throwaway copy) is in `/private/tmp/claude-502/-Users-joao-rodrigues-IdeaProjects-skeptic/c8015f0c-9059-4e46-a4da-0666e77dc0f3/scratchpad`.
