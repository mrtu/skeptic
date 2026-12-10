# Wave UXa review

Scope: `05c2153..db67298` on `master` (FIX-22, FIX-23, ANA-1, OVL-1, the UX contract commit, UX-1 to UX-6 and the coordinator commits between them). Line numbers are valid at `81817ce`, whose code equals `db67298`. **UX-7 (`139bd64`) was merged at 17:49 while this review ran. It is out of scope and not reviewed. It changes `frontend/src/features/jobs/**`, two routes, mocks and `PrsController.java`, so lines cited in those files have moved on `master`.**

I read `CLAUDE.md`, `docs/UX.md`, the first-look feedback, the ten briefs, the M3b review, the tracker and change log, then the sources and tests the wave changed.

How the work ran:
- **Twelve passes.** Eleven sub-reviewers, one per package (FIX-22 in two halves), and my own pass over `bin/build-slot`, the e2e and gate commits, conventions and the seams between packages. I spot-checked the code behind every high and medium finding myself.
- **Builds.** Every build ran in a clean clone of `81817ce` under the scratchpad, never in the repository, one at a time through one queue, each through `bin/build-slot`. 74 queue entries: 15 module checks, the frontend steps, 38 targeted runs of the passes.
- **Baseline:** `CI=true ./gradlew --offline :<module>:check` for all 15 modules, then `yarn test`, `lint`, `prettier`, `ts-lint`, `e2e`, `lint:openapi`, `check-csp` and the MCP schema check. All exit 0, no rerun needed.
- **Mutations:** about 85 small reversions in throwaway overlays. About 64 were caught by the shipped tests, about 21 survived. Each survivor is a finding or a test-gap line below.
- **Scratch tests:** about 170 (JUnit, Vitest, Playwright), each named in the finding it supports.

Nothing in the repository was edited and `git status` is clean. Side effects to know about:
- Two passes ran `bin/check-ownership <ID>` once inside the repository before noticing where it runs. It only reads git.
- The clone's `node_modules` came from `yarn install --frozen-lockfile --offline`, which read the local yarn cache.
- Two Gradle daemons were alive at the end (one started by my first run at 17:17). I left them to idle out, since other agents' builds may share them.
- `~/.skeptic`, launchd and the installed app were not touched. No `claude`, `gh` or network.

How findings are marked: **confirmed by running**, **confirmed by reading**, or **suspicion**. "(M)" means a mutation made the named test fail. IDs carry a package prefix (`F22-`, `F23-`, `ANA1-`, `OVL1-`, `UXC-`, `UX1-` to `UX6-`, `CO-` for coordinator commits, `X-` for cross-cutting).

Path shorthand: `wf/` is `modules/workflows/src/main/java/dev/joao/skeptic/workflows/`, and likewise `app/`, `jobs/`, `ai/`, `graph/`, `mcp/`, `git/`, `core/` for their modules, `fnd/` for findings, `idx/` for index, `rvf/` for reviewfile, `ovl/` for overlay, `ana/` for analyse. `fe/` is `frontend/src/`.

**No blocker. Three highs, all wrong data rather than a security hole. The security questions of the prompt come out well.** What matters most:

- **Fixes:** 45 assigned rows, 39 fixed, 6 partly fixed, none unfixed. N19-1's consequence is still reachable through the merge (F22-1, medium).
- **Carry forward (UX-1):** the trust chain and the locking hold. I found no way for Skeptic's own logic to carry a head without a `REBASE_ONLY` verdict against the file's reviewed head, and no race with a review or an export. But a review with no finding ID can never be carried (UX1-1), a carry can drop the note of a `Status` line (UX1-2), and a carry with pending edits loses the pre-job backup (UX1-3).
- **Addendum (UX-2):** quoting, cleaning and bounds held against everything fed to the real generator. The facts in it are wrong in three flows: a merge from the base lists the base branch's files (UX2-1, high), a review at the same head lists the whole PR as new commits (UX2-2), and what git could not read is shown as "None" or `CODE_CHANGED` (UX2-3, UX2-4).
- **History (UX-3):** a review started without `head`, as the queue screen starts it, never pairs with its own log entry (UX3-1, high). `next` has two dead ends (UX3-2, UX3-3).
- **Overlay reader (OVL-1):** links, paths and parser bombs are well defended. One regex is quadratic on an uncut string under the reader's lock (OVL1-1, high once the reader is wired).
- **Draft (UX-5):** no path to a GitHub write, versions are atomic, limits hold. It goes stale silently and a move to a new head keeps old line numbers (UX5-1 to UX5-4). Fix before UX-10.
- **UI (UX-6):** the CSP holds in both themes, no raw HTML, Monaco stays lazy. The first Escape does not close a Dialog (UX6-1), and `theme.spec.ts` only sees CSP violations of its last page (UX6-2).
- **`GET /api/jobs/{id}/trace` is not served by the app,** yet UX §4 calls it "the existing trace slice" and the merged UX-7 calls it (X-1).
- **`bin/build-slot`:** two processes can take one slot after a stale takeover (CO-1, shown with the unmodified script). Narrow window, cheap fix.
- **The installed app predates the wave.** Its process started on 10 December at 00:52, before every code commit in scope. The main checkout's `frontend/node_modules` also predates UX-6.

## Fix verification

### FIX-22

| ID | Verdict | Evidence |
|---|---|---|
| N19-1 | partly fixed | Fixed for a submission: `fnd/internal/SqliteFindings.java:129-139`, `:196-206`. `OtherJobsDraftsTest.anotherJobsSubmissionOfTheSameIdNeverTakesADraftWithAPendingEdit` and the contract case on SQLite (M, both). Full flow run: the kept draft stays a draft with no id, the next export writes it as its own finding, no file id on two rows. The same takeover through the merge is open: F22-1 |
| NX-1 (backend) | partly fixed | Pool: `app/wiring/IndexWiring.java:154-166`, default `mcp.max-concurrent-calls` + 2, a lower set value is used with one warning. `/file`: `app/api/code/CodeController.java:87-93`, `CodeIntelApiTest.aFileIsServedWhileTheIndexIsBusyWithItsStateUnknown` (M). Lock before snapshot holds only on a path production does not use: F22-4 |
| N19-2 | fixed | `fnd/internal/edits/SqlitePendingEdits.java:319`, `:329-345`. `OtherJobsDraftsTest.undoingTheEditOfADraftAJobStillHoldsKeepsIt`, `aDraftWhosePendingEditWasUndoneIsDiscarded` (M) |
| N19-3 | fixed | `wf/internal/export/PrExport.java:69-78`, `fnd/internal/export/ExporterImpl.java:105-120`. `ExportHandlerTest.anAttemptLeftStagedIsCompletedByTheNextExportJobWithNothingPending`, `ExportBeforeReviewTest.aReviewStartCompletesAnAttemptLeftStagedWithNothingPending` (M, both). The export button still answers 409 `NOTHING_PENDING` before any job (`app/api/findings/EditsController.java:196-199`), as the brief left it |
| N19-4 | fixed | `wf/index/IndexPruner.java:175-201`. `MasterTipsTest.aFailedNightlyNeverCostsTheLastReadyMasterIndex`, `theLatestTwoReadyTipsAndTheOneBeingIndexedAreKept` (M, both) |
| N19-5 | fixed | `BackgroundIndexTest.anExportQueuedAfterAnIndexRunsFirstWhenOneWorkerFrees` (M: the `CASE` at `jobs/internal/JobQueueImpl.java:614` made constant) |
| N20-1 | fixed | `mcp/nav/NavTools.java:99-104`, `idx/SqliteCodeFacts.java:177-182`. `CodeWiringTest.compileErrorsReadThroughTheSnapshotOnASingleReader` (M), `compileErrorsOfABusyPoolAreIndexBusy` |
| N20-2 | partly fixed | `graph/internal/query/Deadline.java` on `System.nanoTime()`, 20 s, checked in `CallerSearch.java:76,113` and `EdgeDiff.java:164,193`. `QueryCostTest.aSearchPastItsTimeEndsTruncated`. A REST search stops too. The wait for the diff's lock is still outside interrupt and deadline: F22-5. Four checks unpinned: F22-8 |
| N20-3 | partly fixed | `graph/internal/paths/EntryPaths.java:55-59`, `RecordedEntryPointsFirstTest`. The tool's output budget cuts the list again, shortest first: F22-7 |
| N20-4 | fixed | `graph/GraphCodeIntel.java:158-179`. `NavigationTest.aPositionJustAfterANameIsOnThatName`. A scratch over a real index agrees in 11 positions. Residue in the `definition` tool: F22-6 |
| N20-5 | fixed | `app/wiring/IndexWiring.java:268-275`. `CodeWiringTest.theIndexJobIsOnForEverySpellingThePropertyBindsAsTrue` |
| N20-6 | fixed | `wf/index/IndexHandler.java:233-254`, `ChildJvmIndexer.java:79`. `IndexChildJvmTest.aFailedRunKeepsItsLogTheNewestFewOnly`. The size cap is unpinned: F22-8 |
| N20-7 | fixed | `ReviewHarness.java:473-484`, `ExportHarness.java:494-505`, `HarnessReadersTest`, `ReviewHarnessReadersTest`, `CatFileBatchTest.grepsStderrIsReadOnAPlatformThread`. By reading |
| N20-8 | fixed | `IndexWiringTest.theNightlyIsDueAtItsTimeByTheAppsClock`, `CodeIntelApiTest.entryPathsOverAnIndexOfMainOnlySayWhatTheEntryPointsLeaveOut` |
| N21-4 | fixed | `app/api/jobs/JobsController.java:111-150`. `JobsControllerTest.anIndexJobNeedsAHeadAPrPinnedOrOneWithAnIndexRun`, `queuedIndexJobsAreCapped`. The cap can be raced: F22-3 |
| N21-5 | fixed | `HumanPassGateWiringTest.theAppsGateSaysUnknownWhileItsProbeHasNoVerdict` builds the real bean |
| NX-2 | fixed | One predicate, `app/wiring/McpWiring.java:108`, used by `ReviewWiring.java:355`. `McpNavigationWiringTest.withTheFlagAbsentTheToolsAreServedAndTheAddendumNamesThem` |
| NX-3 | fixed | `wf/index/IndexHandler.java:203-215`, `idx/IndexStore.java:235-244`, `wf/index/IndexScheduler.java:163-175`. `IndexSchedulerTest.aCancelledOrInterruptedRunIsNotAFailureAndIsEnqueuedAgain`, `aSkippedFailedCommitIsLogged` |
| NX-4 | partly fixed | The prune is not serialised. `SQLITE_BUSY` is matched in the error text only, and the test feeds a hand-written text. A busy database at the start of a store transaction gives a text without the word: F22-2 |
| NC-1 | fixed | `app/api/SpaFallbackController.java:19` forwards `/dev/**`. `SpaFallbackLiveTest` on a real port |
| `SubmissionSink` Javadoc and fakes | fixed | `core/finding/SubmissionSink.java:44-47`, `InMemoryFindings.userEdits`, two contract cases (M on SQLite) |
| `HumanPassProbe` | fixed | `HumanPassProbe.java:199-208`. `LinterProbeTest.anyExceptionFromTheExecutorAnswersUnknownAndFreesTheKey` (M) |
| Staged copies pruned | fixed | `fnd/internal/export/ExporterImpl.java:365-370`. `ExportCrashTest.anAttemptThatLeftStagedKeepsNoCopyOfTheFile` (M). No migration for older attempts |
| `nightly-at` | fixed | Documented as UTC: `app/wiring/IndexWiring.java:67-68`, `modules/app/README.md:35` |
| `@Order` on `CodeProblems` | fixed | `app/api/code/CodeProblems.java:23`, `CodeProblemsOrderTest` |
| Contract texts | fixed | `contracts/openapi.yaml:1361`, `:1289`, `:2072`, `:2408`, `contracts/mcp-tools.json:283`, `:586`. `ContractCodesTest`, `NavToolDescriptionsTest` |
| `referenced` uses `EXISTS` | fixed | `idx/SqliteCodeFacts.java:335-346`, `ReferencedTest` |
| `JdkProcessRunner` | fixed | `modules/cli/.../internal/JdkProcessRunner.java:248-249`, `StartedProcessOutputTest.aProcessThatCannotBeBuiltLeavesItsStdoutFileAlone` |
| `INDEX_RUNNING` and `{reindex}` | fixed | `wf/index/IndexHandler.java:134`, contract, README, `fe/features/jobs/labels.ts`. No `INDEX_BUSY` job error left |
| `IndexProperties` in the README | fixed | `modules/app/README.md:33` |

### FIX-23

29 mutations in two batches, all caught.

| ID | Verdict | Evidence |
|---|---|---|
| NX-1 (screen) | fixed | `fe/features/code/components/CodeScreen.tsx:149-175`. `CodeScreen.test.tsx` "keeps the file on screen when asking again fails", "says a busy first answer is busy", "shows a file whose index state is absent", "says the index state is unknown ... and asks again" (M, each). The same pattern is left beside it: F23-4 |
| N21-1 | fixed | `fe/features/code/monaco/menu.ts:46-59`, `navigation.ts:74-77`, `:183-214`. `menu.test.ts`, `navigation.test.ts` (M). Scratch e2e: the F1 palette lists only the two own entries |
| N21-2 | fixed | `fe/features/code/api.ts:145-146`, `:167-177`. `CodeScreen.test.tsx` "asks the panel's questions again once the commit's index state changes" (M). Runs once per state change |
| N21-3 | fixed, in the UI | `SymbolPanel.tsx:312-316` filters the notes. The app still sends them in both lists. Default mock is `MAIN`-only (`fe/mocks/code.ts:26-29`) (M) |
| N21-6 | fixed | `fe/features/flags/useFeatures.ts:25-39`. "backs off towards its longest wait" (M). Scratch: gaps double to the cap, stop on a known answer, start short again after |
| N21-8 | fixed | `FileDiffCard.tsx:131-143`, `fe/routes/prs.$number.tsx:60-76`. Four tests (M), e2e `code-smoke.spec.ts:170` |
| NX-3 (UI) | fixed | `fe/features/jobs/JobActions.tsx:66-68`, `IndexAgain.tsx:13-18`, `CodeScreen.tsx:170-175`. Tests for 400 and 409 (M). The following poll never ends: F23-2 |
| N20-4 (UI) | fixed, dropped as moot | Rightly: FIX-22's `GraphCodeIntel.at()` takes a caret just after a name. `providers.test.ts` "sends the caret's own column" |
| First look: queue counts | fixed in the UI | `PrSummary` had no counts, so each row reads `/api/prs/{n}/findings` and counts OPEN and REGRESSED (`fe/features/jobs/QueueScreen.tsx:208-219`). Test on the app's shape (M three times). One request per row |
| First look: thread bodies | fixed | `fe/features/diff/components/ZoneList.tsx:94` → `SafeMarkdown html="drop"`. 50 hostile bodies under happy-dom and a Chromium run under the CSP: no element, handler, remote request or violation. Text loss: F23-1 |
| First look: sidebar list | fixed | `fe/features/review/components/FindingsList.tsx:71-75` (M) |
| F12 asks once | partly fixed | `fe/features/code/providers.ts:131-149`. An answer slower than 2 s is asked for twice: F23-3 |
| Busy hierarchy level | fixed | `CallHierarchy.tsx:39-41` (M) |
| `INDEX_RUNNING` label | fixed | `fe/features/jobs/labels.ts:19-20` (M) |
| Truncated wording | fixed | `CallSiteList.tsx:20` (M) |

## New findings

### FIX-22 - backend fixes

**What holds:**
- One row per file id: the kept draft gives up its id in the transaction that inserts the new row.
- Undo deletes only a draft nobody holds, inside the undo's transaction.
- Recovery never runs beside a review or an export of the PR. Its only caller is `PrExport.run`, under the PR writer lock.
- Every code endpoint still reads pinned commits only. `UNKNOWN` is never treated as "not indexed".
- A cut answer always carries `truncated`, and a cut diff is never kept as whole.

**F22-1 - medium - a file finding of the same id still takes the kept draft at the merge**
- **Where:** `fnd/internal/FindingMergerImpl.java:113-129`, `:151`, `:270-282`
- **Defect:** the merge gives a file finding the row of any finding with that file id, so N19-1's fix in the sink is bypassed when the new review wrote the id in its file and stored no submission of it.
- **Scenario:** a review stops with drafts. The user accepts W1 and makes it a Blocker, then starts a new review. The new file has its own W1 and its `submit_finding` was skipped or rejected → the kept row becomes the new W1 with `ACCEPT` and `SEVERITY` still pending. The next export writes the severity change on a finding the user never saw.
- **Fix:** in the merge, treat a live draft with a pending edit that this job did not submit as the sink now does. Add the case to `OtherJobsDraftsTest`.
- **Confirmed:** by running, through `ReviewHandler` with the fake-claude success scenario and through merge and export.

**F22-2 - low - a busy `index.db` at the start of a store transaction still fails the commit for good**
- **Where:** `idx/IndexStore.java:235-244`, `:133`, `idx/JavaIndexer.java:93-107`
- **Defect:** `onlyStopped` looks for `SQLITE_BUSY` in the run's error text, and a busy database at the start of `ready`, `failed` or `begin` surfaces as `CannotCreateTransactionException` without that word.
- **Scenario:** a prune holds `index.db` past the 5 s busy timeout while the child marks its run ready → `FAILED` → no sync and no nightly indexes the commit again.
- **Fix:** decide from the cause chain and store a fixed word, or serialise the prune through the queue as the brief's first option says.
- **Confirmed:** by running, the real `JavaIndexer` with a second connection holding the write lock for 7 s.

**F22-3 - low - the `INDEX` cap counts the scheduler's jobs and is checked outside the queue's lock**
- **Where:** `app/api/jobs/JobsController.java:137-149`
- **Defect:** the count is of every queued `INDEX` job, and count and submit are two steps.
- **Scenario:** more than 20 index jobs queued by syncs → "Index again" answers 409 until the backlog drains. Parallel posts all read the count first → all 202.
- **Fix:** count only API-queued jobs, and take count and submit under one lock.
- **Confirmed:** by reading.

**F22-4 - low - the diff's lock comes before the snapshot only for a caller production does not have**
- **Where:** `graph/GraphCodeIntel.java:315-316`, `app/api/code/CodeIntelController.java:82-84,290`, `mcp/nav/NavTools.java:123`
- **Defect:** both callers of `graphDiff` open their snapshot first and call it on a `reading(f)` view, so a waiter still holds its reader. The test calls the root instance.
- **Scenario:** one review sends four `call_graph_diff` calls without a symbol → one computes, three wait, four readers held. With `skeptic.index.readers` at 4, `/file` answers `UNKNOWN` and a hover 503 while three readers do nothing.
- **Fix:** take the lock where the snapshot is opened, and test through `reading`.
- **Confirmed:** by running. The real pool of 4 through `NavTools`: `active=4, idle=0`, a status read busy after 2,002 ms.

**F22-5 - low - a waiter for the diff's lock cannot be interrupted, and a diff cut at its time is recomputed by each waiter in turn**
- **Where:** `graph/GraphCodeIntel.java:315`, `:323-327`
- **Defect:** the wait is a monitor, the deadline starts after it, and a cut diff is dropped at once.
- **Scenario:** a pair whose whole-commit diff needs more than 20 s, four tool calls at once → one `truncated` answer and three `timeout`, for 30 s of four slots and four readers. Every later call costs 20 s again.
- **Fix:** a `ReentrantLock` with an interruptible `tryLock` for the time left, and keep a time-cut diff for a minute.
- **Confirmed:** by running for the turns (three parallel calls took 331, 632 and 944 ms at a 300 ms limit). The MCP timing by reading.

**F22-6 - low - the `definition` tool just after a library name answers `not_found`**
- **Where:** `mcp/internal/nav/DefinitionHandler.java:62`, `contracts/mcp-tools.json:586`
- **Defect:** for a symbol with no declaration in the index the handler looks the reference up itself, without the end-of-name rule.
- **Scenario:** `java.util.List#size()` at columns 9 to 12. `col` 13 → `not_found`, while `CodeIntel.target` answers the id.
- **Fix:** take the id from `intel.target`.
- **Confirmed:** by running.

**F22-7 - low - the agent still loses the `main` path behind many tests**
- **Where:** `mcp/internal/nav/PathsHandler.java:59`, `mcp/internal/read/OutputBudget.java:262-268`
- **Defect:** the kept paths are sorted shortest first again and the registry drops items from the end until 64 KiB fit.
- **Scenario:** one `main` path and 1,200 `@Test` callers → the tool lists 243 tests and no `main`. From about 250 tests on.
- **Fix:** list recorded entry points first in `PathsHandler`, or in their own array.
- **Confirmed:** by running.

**F22-8 - low, test gap - five of the new checks are pinned by no test**
- **Where:** `graph/internal/query/CallerSearch.java:113-116`, `graph/internal/diff/EdgeDiff.java:193-195`, `graph/GraphCodeIntel.java:327`, `mcp/internal/nav/TestsForHandler.java:161`, `wf/index/ChildJvmIndexer.java:79`
- **Defect:** the deadline in the container loop and the symbol walk, "a time-cut diff is not kept", the interrupt in `tests_for` and the log's size cap can each go with every test green.
- **Fix:** one test each.
- **Confirmed:** by running, all five mutations survived.

**Smaller:**
- `/file` forgives only `IndexBusyException`. Any other index failure is still a 500 for a file git could serve.
- `JobsController.java:130` reads `code.status` outside `CodeProblems`' advice: an `INDEX` post for an unpinned head on a busy pool is a 500.
- A kept draft that gave up its id is left for good when its own job submits the id again (confirmed by running).
- After 10 failed nightlies in a row the last `READY` tip leaves the recorded window and is pruned.
- `GraphDiffHandler.java:75-79` says "Pass a symbol" also when a symbol was passed and time cut it.
- `modules/graph/README.md` and `modules/index/README.md` name none of the time limit, the end-of-name rule, `compileErrors()` or `isReferenced`.

### FIX-23 - frontend fixes

**What holds:** no `dangerouslySetInnerHTML` or `innerHTML` in `frontend/src` or `frontend/e2e`. Hovers stay `isTrusted: false, supportHtml: false`. Invalidation runs once per state change. No stale file after navigation. Monaco is out of the entry bundle.

**F23-1 - low - `html="drop"` drops the text inside block HTML and says nowhere that it did**
- **Where:** `fe/features/review/markdown/SafeMarkdown.tsx:107`, `fe/features/diff/components/ZoneList.tsx:94`
- **Defect:** `skipHtml` removes whole raw nodes, and a CommonMark HTML block runs to the next blank line, so its text goes with its tags.
- **Scenario:** `<details><summary>Why</summary>The cache key ignores the org.</details>` on separate lines → nothing. The same for `<table>`, `<div>`, `<h3>`. A line starting `<!--` with no end swallows the rest of that comment. The agent reads the full body through `github_threads`, the user sees an empty card.
- **Fix:** turn each raw node into its text with tags stripped, or leave an "HTML not shown" mark.
- **Confirmed:** by running, Vitest and Chromium.

**F23-2 - low - after "Index again" the code screen asks for the file every 5 s without end unless the commit becomes READY**
- **Where:** `fe/features/code/api.ts:161-165`, `CodeScreen.tsx:106-107`
- **Defect:** `follow` polls while the state is anything but `READY`, and `reindexed` is never cleared.
- **Scenario:** "Index again", the new run fails for the same cause → a whole `/file` read every 5 s while the tab is visible.
- **Fix:** follow the job the POST returned and stop when it ends.
- **Confirmed:** by running.

**F23-3 - low - F12's hand-off counts its 2 s from the ask**
- **Where:** `fe/features/code/providers.ts:132`, `:146`, `:163`
- **Defect:** `asked` is stamped before the request and checked after the answer.
- **Scenario:** `/definition` answers after 2.2 s → Monaco's jump asks again → that ask is busy → "No definition found".
- **Fix:** stamp when the answer arrives.
- **Confirmed:** by running (2.2 s: 2 asks, 0 locations).

**F23-4 - low - the panel, the hierarchy and the compare view still put the error before the data**
- **Where:** `SymbolPanel.tsx:443`, `:475`, `:495`, `:520`, `CallHierarchy.tsx:39`, `CompareEditor.tsx:21`
- **Defect:** NX-1's pattern was fixed for the file only.
- **Scenario:** a busy `/definition` on a window focus → the whole loaded panel becomes "The index is busy". A failed re-read of the base replaces the diff editor.
- **Fix:** render from `data` with the notice over it.
- **Confirmed:** by running for the panel, by reading for the other two.

**Smaller:** the PR header says "No open findings" while findings load or fail. The queue says "None open" for a PR never reviewed. "Indexing queued: job ..." is a plain `<a href>` (`IndexAgain.tsx:76`), so the trail is lost.

### ANA-1 - change analysis

**What holds:**
- **Determinism:** files sorted by path, symbols by path, line and id. Facts inserted in reverse give an equal `ChangeSet`.
- **A not-`READY` side:** symbols empty, `symbolsAvailable()` false, files keep their layers, and status and symbols are read in one snapshot.
- **No double reporting,** and no hunk-range arithmetic that could be off by one.
- **Layer rules:** first match wins, 107 cases, a malformed resource is refused. No regex is built from PR text unquoted.

**ANA1-1 - medium - only one symbol owns a line**
- **Where:** `ana/internal/changes/SideFacts.java:102-110`
- **Defect:** `ownerAt` returns one symbol per line, so other declarations on that line are never listed.
- **Scenario:** `ON, OFF;` → `ON, OFF, AUTO;` gives `Mode#ON [BODY]` and no ADDED. `record P(int x, int y)` → `(int x, long y)` gives `P#x [BODY]` and nothing for `P#y`. One-line records are the usual case.
- **Fix:** touch every named symbol tied for innermost on the line, then drop the unchanged ones.
- **Confirmed:** by running (five scratch cases). The index side by reading.

**ANA1-2 - medium - overloads touched by one hunk are paired by id order**
- **Where:** `ana/internal/changes/SymbolChanges.java:167-184`
- **Defect:** the SIGNATURE pass takes the smallest id among same-hunk candidates.
- **Scenario:** `foo(int)` retyped to `foo(long)` and a new `foo(Object)` in the same hunk → `foo(int) -> foo(Object) [BODY, SIGNATURE]` plus `foo(long) [ADDED]`.
- **Fix:** prefer an equal normalised body, then the nearest declaration, then the id.
- **Confirmed:** by running.

**ANA1-3 - medium - an "equal body" that is empty pairs unrelated symbols as RENAMED or MOVED**
- **Where:** `SymbolChanges.java:200-226`, `ana/internal/changes/Declarations.java:126-163`
- **Defect:** abstract methods, fields without initialiser, `{}` bodies and types all compare equal.
- **Scenario:** an interface drops `findAll()` and gains `int count()` → `[SIGNATURE, RENAMED]`. `a/Old.java` deleted and unrelated `b/Fresh.java` added → members paired as `MOVED`.
- **Fix:** require a body that carries information. Never move a constructor without its type.
- **Confirmed:** by running.

**ANA1-4 - medium - a `READY` index that skipped the file reads as REMOVED or ADDED symbols**
- **Where:** `ana/internal/changes/ChangeComputation.java:28-30,47`, `ana/changes/IndexAvailability.java:18-25`
- **Defect:** `IndexStatus.skippedUnits` is ignored.
- **Scenario:** head skipped `Foo.java`, a body line changed → `Foo#bar(int) [REMOVED]` with `symbolsAvailable()` true. PR content can cause a skip.
- **Fix:** carry each side's skipped count, and mark such a file "symbols unknown".
- **Confirmed:** by running. That PR content can force a skip is by reading.

**ANA1-5 - medium - a hunk outside every declaration touches nothing**
- **Where:** `SymbolChanges.java:95-113`, `modules/analyse/README.md:32`
- **Defect:** package and import lines map to no symbol.
- **Scenario:** `package a;` → `package b;` in a file that stays put changes every id in it. The change set lists no symbol.
- **Fix:** touch the file's top-level types at both sides when a changed line belongs to no declaration.
- **Confirmed:** by running.

**ANA1-6 - medium - time is quadratic in the size of one hunk, inside the index snapshot**
- **Where:** `SymbolChanges.java:44-49,60,94,302-308`, `SideFacts.java:48-65`
- **Defect:** `FileHunk` is a record over the hunk's whole line list, so every touched line hashes the entire hunk.
- **Scenario:** one added file in one hunk: 10k lines 0.45 s, 20k 1.7 s, 40k 6.8 s. Over 10 minutes near the 16 MiB diff cap, holding one index reader.
- **Fix:** key hunks by position or identity. With that change the three sizes take 0.25, 0.35 and 1.2 s and the 187 tests stay green.
- **Confirmed:** by running, single runs on a loaded machine.

**ANA1-7 - low - annotations are compared as "written or resolved" names.** `SymbolChanges.java:272`. `org.junit.jupiter.api.Test` at base and `Test` at head (an unresolved jar) → a false ANNOTATIONS on every touched method. Fix: compare by simple name when either side is unqualified. Confirmed by running.

**ANA1-8 - low - an annotation argument change is BODY, and nothing beside another kind.** `SymbolChanges.java:264-296`. `@PreAuthorize("isAdmin()")` → `("permitAll()")` with `public` → `protected` is `[VISIBILITY]` alone. Fix: compare the normalised annotation text. Confirmed by running.

**ANA1-9 - low - some layer rules catch more than they mean to.** `modules/analyse/src/main/resources/analyse/changes/layers.json:13-18,29,51`. `polymon/stats/ABTest.java` → `tests`, `polymon/docs/DocsHandler.java` → `docs`, `firewatch/src/migrations/cacheV2.ts` → `migrations`. Fix: take test-only from the index where ready, limit `**/docs/**` to non-code extensions. Confirmed by running on invented paths. Whether netspring has such paths is a suspicion.

**ANA1-10 - low, test gap - six README rules are pinned by no test.** The same-hunk preference, annotation order, the equal-body test for a moved type, the depth tie-break in `ownerAt`, the 4 MiB source cap and the root-first order of `CLAUDE.md` files. Confirmed by running, six mutations survived 187 tests.

**Smaller:** a renamed class in a renamed file reads as REMOVED plus ADDED with only its constructor `[MOVED]`. Normalisation makes `x + ++y` and `x++ + y` equal. `ChangeSet.java:35` says `symbols` "is the whole answer". `contracts/openapi.yaml:1635` still describes `ChangedFile.layer` with ANA-0's names. The brief asked for the types as their own commit, the wave has one.

### OVL-1 - overlay reader

**What holds:**
- **Links:** a link out of the checkout for a module directory, `.ai`, one file, a chain or `global-index.yaml` is refused with an error. A FIFO is refused before it is opened (M).
- **Paths from file content** go through `RepoPath`, `normalize`, `startsWith(root)` and `toRealPath`.
- **Parse bombs:** YAML aliases are never expanded, tags never construct types. A billion-laughs file, 200,000-deep YAML and 300,000-deep JSON each end as one file error.
- **Text:** Cc, Cf, unpaired surrogates, unassigned, private use, U+2028 and U+2029 are removed, and the cut never splits a pair (M).
- **Reload:** 8 threads made 470,000 queries across 60 rewrites and saw only whole states. A broken file keeps its last good parse (M).
- **Mutations:** 10 of 11 caught.

**OVL1-1 - high once the reader is wired - the evidence regex is quadratic on an uncut string, under the reader's lock**
- **Where:** `ovl/internal/read/OverlayParser.java:37`, `:255`, `ovl/read/OverlayReader.java:74`
- **Defect:** `FILE_LINE` is searched with `find()` over a finding's `evidence` string that is neither cut nor cleaned first.
- **Scenario:** one evidence string of 8,000, 16,000, 32,000 and 64,000 characters → load takes 0.2, 0.8, 3.1 and 12.3 s. About 55 minutes for 1 MB. The load runs inside `synchronized current()`, so every query waits.
- **Fix:** cut evidence before matching, replace the regex with a linear scan, and build the snapshot outside the monitor.
- **Confirmed:** by running. No production caller exists until APP-7.

**OVL1-2 - medium - no total bound, and many modules may name one directory**
- **Where:** `ovl/internal/read/OverlayLoader.java:79-84`, `:135-139`
- **Defect:** the caps are per file, and a file is parsed and kept once per module whose `dir` points at it.
- **Scenario:** 400 modules with `dir: polymon` over one 205 KB `index.json` → 40,000 entries, 92 MB. With the defaults about 8 GiB (extrapolated).
- **Fix:** parse each real file once per load, refuse two modules with one `dir`, add total caps.
- **Confirmed:** by running for the 400-module case.

**OVL1-3 - medium - a caller's long symbol id overflows the stack**
- **Where:** `ovl/internal/read/OverlaySymbolName.java:18`, `:31`
- **Defect:** `TYPE` repeats a capturing group, which `java.util.regex` matches recursively, and the caller's `SymbolId` has no length limit.
- **Scenario:** a 10 KB id with 5,000 segments → `StackOverflowError` out of `forSymbol`. The `overlay` tool's `symbol` input has no `maxLength`.
- **Fix:** refuse symbols over 1,024 characters, and check the type with a loop.
- **Confirmed:** by running. The MCP path by reading.

**OVL1-4 - medium - staleness uses the majority commit for every module**
- **Where:** `ovl/internal/read/OverlayLoader.java:194-227`, `ovl/read/OverlayReader.java:185`
- **Defect:** a module whose own `sourceHash` differs, does not resolve or is malformed is still judged against the most common commit.
- **Scenario:** one module names a newer commit where a file was edited. Viewed at the older commit its notes are `stale=false`. With `not-a-hash` in that module only: `stale=false`.
- **Fix:** judge each module against its own resolved hash, stale when it has none.
- **Confirmed:** by running. `docs/WORK.md:157` already calls the vote interim.

**OVL1-5 - low - a failed `global-index.yaml` reload can stick.** `ovl/internal/read/OverlayLoader.java:76`. A file completed between the read and the stamp is recorded as seen, so the last good state stays until some file changes again. Fix: keep the pre-read stamp. Confirmed by running, with a hook added to make the interleaving deterministic.

**OVL1-6 - low - the error list is unbounded for `global-index.yaml`.** `OverlayParser.java:90`, `:108`, `:129`. 200,000 bad items → 200,001 errors. Fix: count per kind. Confirmed by running.

**OVL1-7 - low - one `git rev-parse` per module per load, under the lock.** `OverlayLoader.java:198-216`. 43 processes per reload on the real overlay's size, and every 3 s while its commit is missing. `rev-parse --verify <hex>` also accepts a tree or blob id. Fix: resolve each distinct hash once as `hash^{commit}`. Confirmed by running, the `^{commit}` part by reading.

**OVL1-8 - low - no reload while the clock is behind the last check.** `OverlayReader.java:82`. Fix: set `lastCheck = now` when `now` is before it. Confirmed by running.

**OVL1-9 - low - YAML aliases are read as the anchor's name.** `OverlayParser.java:35`, `:68`. `scopePath: *base` → scope `base/`, with no error. Fix: fail the file with "aliases are not supported". Confirmed by running.

**OVL1-10 - low - a finding written for one overload shows on the others.** `OverlayReader.java:193`, `:285-290`. Fix: also compare parameters with the queried symbol. Confirmed by running.

**OVL1-11 - low - a by-name guess can be fresh for another declaration, and `OverlayQuery` cannot say so.** `ovl/internal/read/SymbolJoin.java:86`, `:97-102`. A same-named symbol in another file gets the notes with `stale=false`, `ambiguous=false`. Fix: no fallback when the entry's file still exists, and a join marker on `OverlayNote`. Confirmed by running.

**Smaller:**
- `SafeFiles` checks the name, then opens by path (`SafeFiles.java:68`, `:114-134`). Open with `NOFOLLOW_LINKS` and check the channel. The read-time size bound is unpinned.
- Any `kind` string in `surfaces.json` becomes an `OverlayNote` kind.
- Stamps ignore permissions. A deleted module file is dropped at once, not kept as last good.
- `global-index.yaml` is capped at 3 MiB by snakeyaml-engine, the README says 16 MiB.
- `InMemoryOverlay.forModule` returns contract and logic notes, the reader does not, and the contract does not pin it.
- `fixtures/README.md:97` still describes the old flat layout.

### UX contract commit

**What holds:** 41 implemented plus 9 pending operations are the contract's 50. `InMemoryRebaseVerdicts` and `SqliteRebaseVerdicts` agree under the contract suite and break a tie by the later write. `JobType.CARRY_FORWARD` takes the PR writer lock (`core/job/JobType.java:31-33`).

**UXC-1 - low - `forHead` hides a verdict for the right pair behind a newer one against another head**
- **Where:** `core/review/RebaseVerdicts.java:19-24`, `wf/rebase/SqliteRebaseVerdicts.java:44-49`
- **Defect:** the port returns the newest verdict for `to` whatever its `from`, and callers drop it when `from` differs.
- **Scenario:** `REBASE_ONLY` for (A → C) is stored, then a sync with `oldHead` B records (B → C) → freshness for a file reviewed at A is `unknown` and the carry answers `NO_VERDICT`.
- **Fix:** a lookup by pair. It fails safe today.
- **Confirmed:** by running.

**Smaller:** `RebaseResult.fromExitCode` is unused and untested. `contracts/openapi.yaml:2177` names a `turn` event that is never emitted and not `tool-result`. `:2112-2113` says `Job.turns` and `tokens` are "so far", but the row is written when a call ends. `:482` and `docs/UX.md:246` still say a comment per open finding. `:2075` and `:2079` repeat a sentence. `commits` is described as `from..to`, the code lists `to ^from ^toBase`.

### UX-1 - rebase verdicts and carry forward

**The prompt's three questions:**
- **A file that was not a pure rebase?** Not through Skeptic's own logic. The head written is the latest snapshot's, the verdict is `forHead(pr, that head)`, and its `from` must equal the file's `Reviewed at head`, all read when the job runs (`wf/carry/CarryForwardHandler.java:255-287`). Mutations of the `from` check and of `HEAD_MOVED` are caught. Everything rests on the exit status of `rebase_check.sh`, which I could not read (see Not checked) and UX1-7.
- **Lost or overwritten edits?** Pending edits are exported first in the same lock, and the file is re-read and byte-checked. Three leaks: UX1-2, UX1-3, UX1-4.
- **A race with a review or an export?** No. The "review queued or running" check runs under the PR writer lock. In the real queue a carry behind a running review ends `ALREADY_CURRENT`, and a review enqueued mid-carry waits.

**Also holds:** no reference to `ClaudeRunner` or cost recording in the carry packages. Nothing untrusted is copied into the new entry. Every exit code 0, 1, 2 is stored, any other exit stores nothing.

**UX1-1 - medium, high if finding-free reviews are common - a review with no finding ID can never be carried forward**
- **Where:** `wf/internal/carry/CarriedFile.java:102-136`, `:150`, `rvf/internal/edit/LogEntryAppender.java:48-50`
- **Defect:** a file with no ID gives zero rows, and the editor refuses an entry with no rows.
- **Scenario:** a clean Approve with no findings is rebased, sync stores `REBASE_ONLY`, the status says `rebased` with `next: CARRY_FORWARD` → the job fails every time with `EDIT_REFUSED`. The file is untouched and the only way on is a paid re-review.
- **Fix:** learn from the real linter what a `human pass` entry looks like for a file with no ID, write it, and let `isCarriedTo` recognise it without rows.
- **Confirmed:** by running.

**UX1-2 - medium - the carry rewrites a finding's `Status` line when its qualifier is not in parentheses**
- **Where:** `rvf/internal/edit/LogEntryAppender.java:158-176`, `rvf/internal/edit/FindingEditor.java:245-249`, `CarriedFile.java:172-177`
- **Defect:** `CarriedFile.inFindings` reads the first word, `FindingEditor.currentStatus` only strips a parenthesised note, so the appender sees a disagreement and replaces the value.
- **Scenario:** `**Status:** Open - partially addressed, see the thread` → `**Status:** Open` after the carry. The job is `SUCCEEDED` and says nothing. An export does the same.
- **Fix:** one shared reading of the status word in `currentStatus`, and a byte comparison of the block in a carry test.
- **Confirmed:** by running (dash and semicolon qualifiers rewritten, `Open (reduced)` kept).

**UX1-3 - medium - a carry that exported first overwrites, or deletes, the only backup of the file as it was**
- **Where:** `CarryForwardHandler.java:380`, `:383`, `fnd/internal/export/ExporterImpl.java:250`, `fnd/export/ExportBackups.java:29-31`
- **Defect:** the backup name is keyed by job ID, and the export inside the carry uses the same job.
- **Scenario:** a pending edit plus a carry → the backup holds the file after the export. On `CONFLICT` no backup is left at all.
- **Fix:** a second name for the carry's backup, and never remove a backup the export wrote.
- **Confirmed:** by running.

**UX1-4 - low - what the export-first step did is reported only when the carry succeeds and edits were written.** `CarryForwardHandler.java:327-334`, `:391`. A lapsed edit is never mentioned, and "nothing was written" can follow an export that wrote. Fix: emit `export-outcome` whenever the export ran. Confirmed by running.

**UX1-5 - low, test gap - three guards have no test.** The reviewed-head check on the file re-read after the export (the mutation survived 36 tests), `CARRY_FORWARD` in the PR writer lock, and a `skill`-tagged test that lints a carried file with the real linter. Only the test double `DocumentedRulesLint` has ever judged one.

**UX1-6 - low - a second job on an already carried review ends `SUCCEEDED: CARRIED_FORWARD`.** `CarryForwardHandler.java:265-269`. The restart shortcut cannot tell a new job from a restarted one, so the history shows two carries for one entry. Fix: a code of its own. Confirmed by running.

**UX1-7 - low - the verdict's key has no base, and SYNC `oldBase`/`oldHead` params win over the review file.** `app/api/jobs/NewJobs.java:123-126`, `wf/sync/SyncHandler.java:155-157`. A caller with the session token can record a verdict for the file's head against a base of their choice. The carry compares only `from`. Fix: store the old base and compare it with the file's `Base SHA`. Confirmed by reading. Not reachable by a PR author.

**Smaller:** the `CARRY_FORWARD` 400 echoes every param key unbounded (`NewJobs.java:139-141`). `modules/workflows/README.md:81` says an API export is not under the queue lock, it is. `app/api/findings/EditsController.java:60` `WRITERS` lacks `CARRY_FORWARD`. Flow steps are not re-mapped, only anchors.

### UX-2 - since the last review, and the user's context

**The prompt's question - can the context or the since data inject instructions, break the quoting or exceed the bounds?** No way found.
- **Fence:** longer than any backtick run, computed after cleaning and cutting (`ai/internal/rundir/AddendumGenerator.java:319-326`, `:371-378`). 25 hostile contexts stayed inside one block under a strict CommonMark scan.
- **Characters removed:** Cc except tab and newline, every Cf, Zl, Zp, lone surrogates, private use, unassigned. CR and CRLF become LF.
- **Since items:** one line each, cleaned, cut at 200 code points, in a fenced block introduced as data. IDs, severities, counts and SHAs are typed values.
- **Cap, in three places:** the API, `wf/review/ReviewParams.java:84-90` for any other path, and the generator's cut.
- **Bounds:** the section stayed bounded in every worst case (5,631 characters in ASCII, 6,807 with backtick runs).
- **Prompt and resume:** argv stays `/code-review <N>`, a resume reuses the same addendum file.
- **`/since`:** a `from` other than the file's head must be pinned by this PR's own snapshots.

**UX2-1 - high, medium if the team only rebases - a base branch merged into the PR turns the file list into the base branch's changes**
- **Where:** `wf/internal/since/Interdiff.java:65-68`
- **Defect:** when the previous head is an ancestor of the new one, the files are the plain diff of the two heads, which includes everything a merge from the base brought in.
- **Scenario:** reviewed at `pr`, master (250 new files) merged into the branch ("Update branch"), then one PR commit adding `src/fix.txt` → `files` is 200 base files, `truncated=true`, and `src/fix.txt` is in neither the model nor the addendum, under the words "Measured by Skeptic from git".
- **Fix:** use the interdiff whenever the base moved. With the fast path removed, every existing `*Since*` test still passes.
- **Confirmed:** by running, and with the mutation.

**UX2-2 - medium - a review again at the same head lists every commit of the PR as "since the previous head"**
- **Where:** `wf/internal/since/GitCommitLog.java:54`
- **Defect:** an excluded commit equal to `to` is dropped from the range, so with `from == to` git lists the whole PR.
- **Scenario:** a review file at head H and a REVIEW job at H (a second review with a context, or one after a carry forward) → seven commits listed, "Files changed: None". `GET /since` for a current review does the same.
- **Fix:** drop the filter, or say "same head".
- **Confirmed:** by running, through `ReviewHandler` with fake-claude.

**UX2-3 - medium - what Skeptic could not read reaches the agent as "None." and "there are more"**
- **Where:** `wf/since/SinceLastReviews.java:128-143`, `AddendumGenerator.java:236-238`, `:286-289`, `GitCommitLog.java:63-69`
- **Defect:** one `truncated` flag stands for "cut at the limit" and "git failed".
- **Scenario:** previous head not in the clone → "there are more", then "None." for commits and files. One PR commit with a first paragraph over 4 MiB, which the PR author controls, blanks the whole commit list.
- **Fix:** keep "not read" apart from "cut" for each list, and bound the subject in git.
- **Confirmed:** by running.

**UX2-4 - medium - an anchor git could not map is reported as `CODE_CHANGED`**
- **Where:** `wf/since/SinceLastReviews.java:160-164`, `:184-203`
- **Defect:** every `LOST` remap whose file exists at the target becomes `CODE_CHANGED`, though FIN-2 also returns `LOST` for an unknown commit, a timeout and a diff over 16 MiB.
- **Scenario:** a pure rebase over a base that moved by 17 MiB, eight findings on untouched lines → all eight `CODE_CHANGED`, `truncated=false`.
- **Fix:** claim `CODE_CHANGED` only when the mapping ran.
- **Confirmed:** by running.

**Smaller:**
- With 200-character authors and subjects only 3 commits fit. Over budget the addendum keeps the oldest commits while the model keeps the newest 50.
- Findings over budget lose their anchor state, the one fact neither `previous.md` nor the tools have.
- The "more" note names `history`, `source` and `plan`. None lists commits or files between two heads.
- A dropped rename is listed `MODIFIED +0 -0` (`Interdiff.java:122`).
- A failing direct diff runs once per finding, under the PR lock and on each `GET /since`.
- Three mutations survived: no test pins the handler's catch around the since reader, equal heads, or a merge from the base.

### UX-3 - review status, history, tree, `Meta.githubUrl`

**What holds:**
- **Freshness:** none, current, rebased, stale and unknown match UX §3.2, and the status compares the same pair as the carry handler (M on the `from` filter and the running job types). Around a real carry forward: rebased → running → current.
- **Verdict mapping:** case, emphasis and a final full stop ignored, anything else `OTHER`, cut at 2,000.
- **Tree:** the same pinned refusal as `/file`. Over real git: an unpinned commit is 404, `src/../..` is 400. `ls-tree` gets an argument array with `<sha>:<path>` as one argument. Names starting `-` or `:`, `:(glob)x`, `^{tree}` and `~1` resolve literally on git 2.50 and 2.56.
- **`Meta.githubUrl`** comes only from configuration, checked as `https` at start-up.

**UX3-1 - high - a REVIEW enqueued without `head` never pairs with the entry it wrote**
- **Where:** `app/api/prs/ReviewHistory.java:226-229`, `app/api/jobs/NewJobs.java:69`, `jobs/internal/JobQueueImpl.java:812`
- **Defect:** a REVIEW pairs only with an entry that names the job's head, but a job enqueued without `head` is stored with `""` and never updated.
- **Scenario:** Review from the queue screen, which sent no head → two history rows for one run. The job row has no verdict, findings or head, its own entry appears as `FILE_LOG`, `runs` is 2. `bin/skeptic review` sends the head and is fine.
- **Fix:** take the reviewed head from `ReviewRuns.find(job).head()`, or pin the latest snapshot's head in `NewJobs`.
- **Confirmed:** by running for the pairing and the stored blank head. A REVIEW job end to end was not run. Whether UX-7's new dialog sends a head is not checked.

**UX3-2 - medium - `next: SYNC` where no sync can help, and the verdict is lost with the head**
- **Where:** `app/api/prs/ReviewStatuses.java:103-109`, `:191-202`
- **Defect:** every review whose head is unknown becomes `unknown` with `next: SYNC`, and the verdict is read through `Metadata`, which is empty unless `Reviewed at head` is a full SHA.
- **Scenario:** a file with a short or missing `Reviewed at head` (DESIGN §1.1: 64 of 215 files) → `unknown`, no verdict, `SYNC`, for ever. The same for a recorded `UNREACHABLE`.
- **Fix:** `RE_REVIEW` when a review exists but its head is unknown or `UNREACHABLE` is recorded. Read the `Verdict` row independently of the head.
- **Confirmed:** by running for the status, by reading for the sync side.

**UX3-3 - medium - `next` does not know a stopped review, a lint-failing file or UX1-1**
- **Where:** `ReviewStatuses.java:191-202`, `:239-242`
- **Defect:** `next` comes from freshness and queued or running jobs only.
- **Scenario:** a resumable review and a `rebased` PR → `next: CARRY_FORWARD`, which the handler refuses. In the same state `RE_REVIEW` starts a new paid review that discards the stopped one's drafts.
- **Fix:** let the status ask `ResumableReviews` and the cached lint state. Add `RESUME` to the contract.
- **Confirmed:** by running for the status, by reading for the handler.

**UX3-4 - medium - pairing by kind, day and order misattributes entries**
- **Where:** `ReviewHistory.java:211-241`
- **Defect:** a job takes at most one entry, chosen by kind, day, head and age. Nothing records which entry a job wrote.
- **Scenario:** a re-review that exports first writes two entries, so its `human pass` is listed as run outside Skeptic. An export on a moved PR takes a same-day carry forward's entry. A review that promoted and ended `NEEDS_ATTENTION` is two rows.
- **Fix:** record the entry heading a job wrote at promotion and pair on that.
- **Confirmed:** by running (four tests).

**UX3-5 - low - a submodule entry whose commit is in the clone is listed as that commit's root**
- **Where:** `git/internal/RealGitObjects.java:213-218`
- **Defect:** `git ls-tree <sha>:<path>` peels a gitlink's commit to its tree.
- **Scenario:** a PR adds a 160000 entry `sub` naming any commit of the same repository → `GET /tree?path=sub` lists the root of that unpinned commit. One level, names only.
- **Fix:** resolve with the `--batch-check` reader and require type `tree`.
- **Confirmed:** by running.

**UX3-6 - low - the list is one read for the jobs table only**
- **Where:** `app/api/prs/PrsController.java:127-132`, `ReviewStatuses.java:205-223`
- **Defect:** per PR the list still runs `snapshots.latest`, one `forHead` query when the head moved, and one listing of the whole reviews directory plus a read and hash. The test counts none of these.
- **Scenario:** 300 PRs over 500 files take 220-310 ms per call on a warm cache.
- **Fix:** list the directory once per request, add bulk reads.
- **Confirmed:** by reading, cost by running.

**Smaller:** `?path=` (empty) is 400 though `TreeListing.path` is `""` for the root. A folder past 16 MiB of `ls-tree` output is a 500, not `truncated`. Any non-zero `ls-tree` exit is a 404. `ReviewHistory.cut` counts UTF-16 units, so a 2,000-emoji context shows as 1,000. `openFindings` counts by ID letter, not current severity. Job days are UTC and log days local. `modules/git/README.md` has no `tree` section.

### UX-4 - trace steps over SSE

**The prompt's three questions:**
- **Bounded and cleaned?** Yes, with gaps. ESC sequences are removed whole, C0, C1, DEL, bidi controls and lone surrogates go, cuts are in code points. Tool names are limited to 80 safe characters. Hostile shapes never throw, and the listener is wrapped (`ai/internal/runner/RunExecution.java:282`). A detail is at most about 1.5 KB against a 2 KB store cap. Gaps: UX4-3, UX4-5.
- **Paths outside the run hidden?** For `file_path` and `path`, yes: `..`, shared prefixes, the run root and `control/` all show as `(outside the run)` (M). Not for strings the agent writes elsewhere: UX4-4.
- **SSE order and replay right?** Yes, by reading. The sequence is assigned inside the insert transaction, the relay subscribes before its first read, and a stalled tab blocks only its own virtual thread. A bad `Last-Event-ID` replays all.

**UX4-1 - medium - the live cost and "tokens out" are low on every run**
- **Where:** `wf/internal/trace/TraceSteps.java:170-201`, goldens in `fixtures/jobs/trace-steps/`
- **Defect:** the estimate sums `message.usage` of each streamed assistant event, whose `output_tokens` is the count when the block was emitted.
- **Scenario:** `budget-exceeded.jsonl`: the last `USAGE` has 5 tokens out and $0.000520, its `RESULT` 2,188 and $0.001612. All seven traces under-count. A review with long thinking shows a fraction of its cost against the budget until the end.
- **Fix:** estimate output from the `system/thinking_tokens` events plus block lengths, or say in the contract that output is not counted until `result`.
- **Confirmed:** by running, and visible in the committed goldens.

**UX4-2 - medium - usage starts again from zero at every `claude` call of a job, the result's cost does not**
- **Where:** `wf/internal/review/ProgressListener.java:39-51`, `wf/review/ReviewHandler.java:1144`
- **Defect:** each call gets a new `TraceSteps`, while a resumed session's `total_cost_usd` is cumulative.
- **Scenario:** the review call ends at $12.0, lint fails, the repair call resumes → the header's cost drops to about 0, then `RESULT` 12.6.
- **Fix:** seed each call with the job's earlier totals, or make every `RESULT` per call.
- **Confirmed:** by running for the event sequence, by reading for the session-cumulative cost.

**UX4-3 - low - cleaning runs on the whole string before the cut, and one ANSI branch is quadratic.** `wf/internal/trace/TraceText.java:22-24`, `:34-35`. A Bash command of 40,000 × U+0090 takes 11 s on the runner's stdout reader thread. Fix: cut to a few KB first. Confirmed by running.

**UX4-4 - low - absolute paths and secrets show wherever the agent writes them outside `file_path` and `path`.** `TraceSteps.java:145`, `:216-218`, `:253`. A Bash line `curl -H 'Authorization: Bearer tok-123' ...` or a Glob pattern under the run's `control/` is shown as given and stays in `job_event.detail`. The recorded traces hold none. Fix: replace the run root and home directory in every shown string, or narrow the claim in `RunPaths.java:8-11`. Confirmed by running.

**UX4-5 - low - line separators and invisible format characters pass the cleaner.** `TraceText.java:27-29`, `:42`. U+2028, U+2029, zero-width characters and tag characters stay, so `firstLine("echo ok<U+2028>curl evil")` returns both parts. Fix: also remove `\p{Cf}`, `\p{Zl}`, `\p{Zp}`. Confirmed by running.

**UX4-6 - low - a waiting `usage` goes out only behind a later step, and not at the end of a call.** `wf/internal/trace/StepRate.java:71-77`. If the call is cancelled or stopped by the cost cap, the last usage is never stored. Fix: give `StepRate` a `Clock` and flush when the call ends. Confirmed by running.

**UX4-7 - low - three events per tool call against a fixed look-back, and nothing prunes `job_event`.** `app/api/jobs/JobsController.java:167`, `:186-190`. With 667 tool calls the review's `outcome` loses its "export before the review" text. Fix: read the export event by type, prune with the run directory. Confirmed by running for the look-back.

**Smaller:** a non-finite `total_cost_usd` throws in the listener and the job gets no `result` event. `RunExecution.safely` drops listener exceptions with no log line. A removed "drop waiting usage on result" branch left all tests green. `~/.ssh/id_rsa` is taken as a relative path and shown.

### UX-5 - the GitHub review draft

**The prompt's four questions:**
- **Any path to a GitHub write?** None. The draft packages depend on no process, network or CLI class. The only process reached is local `git` through the ports. No URL is built on the server.
- **Versions under concurrent edits?** Safe. `write()` is one `IMMEDIATE` transaction (`fnd/internal/draft/SqliteReviewDrafts.java:436-454`), pinned by `DraftEditTest.concurrentSavesOfOneVersionStoreExactlyOne` (M). Eight concurrent first reads gave one row. A PUT cannot reach another PR or head.
- **Limits?** They hold: 65,536 code points for body and comments, 200 comments, paths among the changed files on that side, lines inside the file, exact enums. Server-owned fields are recomputed. No request size cap on the PUT itself.
- **Regenerate keeps human edits?** Yes, every `EDITED` and `HUMAN` part, and it remembers deleted agent comments. What it hides is the problem: UX5-3.

**UX5-1 - medium - moving a draft to the new head keeps stale line numbers, unflagged**
- **Where:** `SqliteReviewDrafts.java:100-108`, `:141-147`, `:329-359`
- **Defect:** an outdated draft is served with each comment's state but never its new lines, and a save with `head` = latest re-checks only path and file length.
- **Scenario:** W1 at line 9, `head2` inserts two lines. GET says W1 `MOVED`. PUT the same draft with the new head → 200, `outdated: false`, W1 still on line 9, now another line. A human comment stays on the wrong line for good. A client that re-places an agent comment makes it `EDITED`.
- **Fix:** let the server carry the draft: remap each comment the client did not re-place, or refuse a move that leaves a `MOVED` or `LOST` comment at its old numbers.
- **Confirmed:** by running.

**UX5-2 - medium - a draft is generated once, never refreshed, and never says the review changed**
- **Where:** `SqliteReviewDrafts.java:288-295`, `:185`
- **Defect:** the first GET pins whatever exists then.
- **Scenario:** any GET before the review is promoted (no token needed) stores an empty `HUMAN` draft, and after the review GET still returns it empty. After a re-review, an export or a carry forward GET serves the old draft with nothing said.
- **Fix:** regenerate on read while the draft is untouched and the file hash or head differs. Otherwise serve a flag.
- **Confirmed:** by running.

**UX5-3 - medium - an edited body hides everything a re-review puts in the summary, and `changed` is empty**
- **Where:** `SqliteReviewDrafts.java:188-197`, `:214-218`
- **Defect:** body origin is all or nothing, kept parts are not reported, and the generated text is not served.
- **Scenario:** the user appends "Thanks!" to the summary. The re-review closes S1 and N1 and raises W3 with no anchor. Regenerate → `changed: []`, the body still lists S1 and N1, W3 is nowhere. By the user's decision suggestions and nits live only in the summary, so this is the normal state of an edited draft.
- **Fix:** return what was kept but differs, or serve the generated body beside the user's.
- **Confirmed:** by running.

**UX5-4 - medium - pending human-pass decisions are not in the draft**
- **Where:** `fnd/internal/draft/DraftGenerator.java:130-137`
- **Defect:** a void, text or severity edit changes the store only at export, and the generator never reads pending edits.
- **Scenario:** the user voids `7951-W1` as a false positive, then opens the draft → W1 is an agent line comment with the agent's text.
- **Fix:** skip findings with a pending void and apply pending text and severity.
- **Confirmed:** by running, over HTTP on the real store.

**UX5-5 - low - a review file with a finding id twice gives a draft that cannot be saved as read.** `DraftGenerator.java:96-116`. GET returns two comments with one id, PUT of that draft is 400. Fix: the first block of an id wins. Confirmed by running.

**UX5-6 - low - a diff git cannot give is a bare 500 on every draft call.** `fnd/internal/draft/DraftLines.java:63-89`, `app/api/drafts/DraftsConfig.java:27-46`. Each call runs `git diff` again for up to 30 s, where `/files` answers 503 `DIFF_UNAVAILABLE` and remembers. Fix: go through `PrDiffs`. Confirmed by running at the store, the 500 by reading.

**UX5-7 - low - a heading-like line cuts the Summary or a finding.** `rvf/internal/ReviewFileParserImpl.java:18`, `:122-127` (older, fence-blind), surfaced by `DraftGenerator.java:203-235`. A `# build first` line inside a fenced block ends the comment at the opening fence. Fix: make the parser fence-aware. Confirmed by running.

**UX5-8 - low - the event is `APPROVE` for any verdict that starts with "approve".** `DraftGenerator.java:253-262`, against UX-3's exact match in `app/api/prs/ReviewHistory.java:79-98`. `Approve once 101-W1 is fixed` → `APPROVE`, while the queue badge says `OTHER`. Fix: share UX-3's rule. Confirmed by running.

**Smaller:** a lone surrogate is answered by the PUT and stored as `?`. `posted` stays ticked when regenerate rewrites the text. With 200 comments, regenerate drops a new warning silently. No way back from a deleted or edited agent comment. No dry run for the confirmation UX §5 wants. `DraftsReachNoGitHubTest` checks direct dependencies only.

### UX-6 - theme, tokens, shell, shared UI

**The prompt's four points:**
- **CSP in both themes:** zero violations on `/`, `/jobs`, a job, `/prs/18287` with a finding open and the code screen, in Light and Dark, measured with a collector that survives navigations and a negative control. No inline script: the theme is set by the module (`fe/ui/bootstrap.tsx:21`). Both Radix menus are `modal={false}`.
- **No raw HTML:** no `dangerouslySetInnerHTML`, `innerHTML` or `title=` in the package. `Tooltip` renders a text node. `safeHttpsUrl` returns the parsed `href`, and refuses user info, protocol-relative, `blob:` and a tab-split `javascript:`.
- **Monaco out of the entry:** `fe/monaco/theme.ts:1` is `import type`. Entry 787 kB, Monaco in a lazy 3.28 MB chunk. `bundle.spec.ts` passes.
- **Accessibility:** every text token is at least 4.57:1 on `--sk-bg` and `--sk-bg-subtle` in both themes, and the contrast test fails on a weak token (M). Every header tab stop has a 2 px ring. A tooltip opens on focus and closes on Escape. Gaps: UX6-1, UX6-10.

**UX6-1 - medium - the first Escape does not close a Dialog**
- **Where:** `fe/ui/Dialog.tsx:81`, `fe/ui/Tooltip.tsx:49`
- **Defect:** `showModal()` focuses the Close button, its tooltip opens on focus, is portalled to `body` below the modal's top layer, and Radix's capture listener calls `preventDefault()` on the Escape that dismisses it.
- **Scenario:** press `?`, press Escape once → the dialog stays open and only the hidden tooltip goes. Every Dialog that UX-7 and UX-8 build inherits this.
- **Fix:** pass the dialog element as `container` to the Radix portals, and start focus on the dialog body.
- **Confirmed:** by running in Chromium: `dialogOpen: true` after the first Escape, `false` after the second.

**UX6-2 - low, test gap on the wave's CSP arbiter - `theme.spec.ts` only sees CSP violations of the last page**
- **Where:** `frontend/e2e/theme.spec.ts:26-35`
- **Defect:** the collector keeps violations in `window.__violations`, which the init script resets on every `page.goto`, and it is read once after five navigations.
- **Scenario:** a violation on `/`, `/jobs`, the job page or the PR page, in either theme → all five tests pass.
- **Fix:** collect in Node through `page.exposeFunction`, and add a negative control.
- **Confirmed:** by running. A mutant `__root.tsx` with an inline script on every screen but the code screen left `theme.spec.ts` 5 of 5 green, while `csp.test.ts:26` failed.

**UX6-3 - low - `SplitButton disabled` leaves its menu live.** `fe/ui/SplitButton.tsx:50,66`. The queue disables the action while a review starts, the user picks a menu item → a second job request. Fix: disable the trigger too. Confirmed by running.

**UX6-4 - low - the registry checks scopes on registration but ignores them on dispatch.** `fe/ui/shortcuts.ts:170-174`, `:224-239`. Two panes register `j` in two scopes → no conflict error, the second never runs. Fix: dispatch to the scope that owns focus, or reject the same key in two live scopes. Confirmed by running.

**UX6-5 - low - text targets are too wide, and Escape and Enter are taken where the browser needs them.** `shortcuts.ts:135-144`, `:219-230`. A focused checkbox swallows `j` and `v`. A registered `escape` runs while a dialog is open and the dialog does not close. A registered `enter` is taken from a focused button. Fix: narrow to text-like inputs, return for Escape while `dialog[open]` exists, let Enter through on buttons and links. Confirmed by running for the registry. Latent, UX-6 registers neither key.

**UX6-6 - low - a symbol typed with Option or AltGr never matches.** `shortcuts.ts:118-129`. UX-8's `[` and `]` on a Portuguese, German or Spanish Mac layout do nothing. Fix: ignore `altKey` for printable non-letter keys. Confirmed by running.

**UX6-7 - low - a Dialog closes when a drag ends on the backdrop.** `Dialog.tsx:70-73`. Select text in a field and release past the edge → the dialog closes with what was typed. Fix: require `pointerdown` and `click` both on the dialog element. Confirmed by running. Under StrictMode a Dialog mounted open also closes itself (dev only).

**UX6-8 - low - one frame in the system's theme before the stored choice applies.** `fe/ui/bootstrap.tsx:21`, `frontend/index.html:12`. Fix: a small external script in `<head>`, allowed by `script-src 'self'`. Confirmed by running.

**UX6-9 - low - a theme chosen in another tab is not followed.** `fe/ui/theme.ts:84-95`. Fix: a `storage` listener. Confirmed by running.

**UX6-10 - low - line numbers on changed diff lines are below AA.** `fe/features/diff/diff.css:174,208-216`, `fe/styles/tokens.test.ts:78-91`. `--sk-fg-muted` on the diff number backgrounds: dark added 3.13:1, dark removed 3.79:1, light removed 4.35:1. The test ignores alpha and these pairs. Fix: `--sk-fg` there, and composited pairs in the test. Confirmed by running for the colours.

**Smaller:** the hex grep test matches hex only, `rgb(1, 2, 3)` and `white` pass though the README says otherwise. No `event.repeat` check, so a held `⇧D` cycles the theme. `Tabs` arrows with Command or Alt still move the tab. `RelativeTime` and `Badge` always add a tab stop, so a 30-row queue gains over 100. The primary button's hover is 3.97:1 in dark. An `OTHER` verdict puts unbounded review file text into a `nowrap` badge.

### Coordinator commits

**`bin/build-slot` - the prompt's three questions.** In normal use it holds: a slot is taken with `mkdir`, which is atomic, and released on exit and on a signal. 25 trials of 30 simultaneous contenders and 40 trials of 40 staggered contenders on a stale slot gave no overlap. But:

**CO-1 - low - a stale-slot takeover can delete a live slot, and a release removes a slot it no longer owns**
- **Where:** `bin/build-slot:44-48`, `:25-29`
- **Defect:** reading the pid, testing it and `rm -rf` are three steps, and `release` removes `$held` without checking the pid file is still its own.
- **Scenario:** slot holder died. B reads the dead pid, A removes the slot, C takes it, B's `rm` lands → C's live slot is gone and the next waiter takes it too. When C ends it removes that waiter's slot.
- **Fix:** take over by an atomic rename (`mv slot slot.dead.$$`, then remove), and release only when the pid file holds `$$`. Or hold a `lockf` lock on a descriptor the build inherits.
- **Confirmed:** by running. The unmodified script, one slot, a scratch slot directory, one contender's `rm` slowed by 2 s through a `PATH` shim: C held from t+1 s to t+10 s, A took the slot at t+5 s, B at t+12 s while A ran until t+14 s.

**CO-2 - low - the slot belongs to the wrapper's pid, not to the build.** `bin/build-slot:39-41`. A `SIGKILL` of the wrapper leaves the build running and the slot looking dead → a third build. A reused pid leaves a slot held for good. A holder killed between `mkdir` and the pid write leaves a slot that is never taken over. Confirmed by reading.

**CO-3 - low - no re-entrancy guard.** A wrapped command that itself calls `bin/build-slot`, twice at once, waits for ever. No such nesting exists in the repository today. `SKEPTIC_BUILD_SLOTS=0` waits for ever too. Confirmed by reading.

**CO-4 - low - the per-checkout e2e port can land on a busy port.** `frontend/playwright.config.ts:6-8`. 7780 + hash mod 2000 covers 8000, 8080, 8443, 8888, 9000, 9229 and 9323. With `reuseExistingServer: false` such a checkout fails e2e on every run until `E2E_PORT` is set. Two checkouts collide 1 time in 2,000. Fix: probe for a free port from the hashed start. Confirmed by reading.

**CO-5 - low - two retries in the gate let a CSP test that fails one run in three pass.** `frontend/playwright.config.ts:15`, `bin/check:29`. Fix: `failOnFlakyTests`, or no retry for `csp` and `theme`. Confirmed by reading.

**Smaller:** the tracker row for FIX-22 says "prune serialised" (`docs/WORK.md:93`), the code took the other option. Every brief in scope still says `status: ready`. UX-1's commit touches `modules/workflows/README.md`, which its `owns` list omits though its Deliver asks for it. `e2e/server.mjs` listens on all interfaces (older).

### Cross-cutting

**X-1 - medium - `GET /api/jobs/{id}/trace` is not served, and the round builds on it**
- **Where:** `modules/app/src/test/resources/api/pending-operations.txt:3`, `docs/UX.md:233`, `docs/wp/UX-4.md:55`, `docs/wp/UX-7.md:39`, `fe/features/jobs/TraceViewer.tsx:21`
- **Defect:** UX §4 calls it "the existing trace slice" and UX-4's brief leaves it "unchanged", but no controller maps it. No package of the round owns it.
- **Scenario:** click a step in the live trace against the real app → 404. The mocks hide it. At `139bd64` UX-7's `traceSlice.ts:27` calls it.
- **Fix:** give it an owner. When built, it serves raw stream-json lines, which hold what UX §4 lists as never shown (thinking, `system/init`, the addendum), so it needs UX-4's cleaning and path rules.
- **Confirmed:** by reading, at both commits.

**X-2 - low - one concept, two rules, three times**
- **Untrusted text:** four cleaners with three removed sets. `AddendumGenerator.withoutControls` and `wf/internal/since/UntrustedText.java` (two copies of one rule), `ovl/internal/read/Text.java` (the same set), `wf/internal/trace/TraceText.java` (keeps Cf, Zl, Zp: UX4-5). Put one in `core`.
- **Anchor state:** the same lost anchor is `LOST` in `GET /draft` (`SqliteReviewDrafts.java:384-390`) and `CODE_CHANGED` in `/since` (UX2-4).
- **Verdict:** exact match in the status, prefix match in the draft (UX5-8).
- **Confirmed:** by reading.

**X-3 - low, drift**
- `modules/findings/README.md` has no word on the draft store. The workflows and ai READMEs do not mention since-the-last-review or the two addendum sections. `modules/app/README.md` names none of `/reviews`, `/since`, `/tree`, `/draft` or `githubUrl`. The briefs did not grant these files.
- `docs/DESIGN.md` was not touched by the wave: no `CARRY_FORWARD`, draft, trace steps or `/tree` in §5, §12, §13.

**Conventions - hold.**
- Each package commit touches only its brief's `owns` paths (my own script over git, per commit against the brief at that commit), with the one README exception above.
- No `.internal` import crosses a module. Every main package has a `@NullMarked` `package-info.java`.
- No process start outside `cli`. No wall-clock call outside `Clock` in main code. `Deadline` and `StepRate` use monotonic or event time, as timeouts.
- Spring outside `app` is `jdbc` and `transaction` only. No Jackson 2 `databind` import.

## Test counts observed

From the JUnit XML of the baseline in the clean clone of `81817ce`, 10 December, 17:15 to 17:25.

| Module | Suites | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| core | 10 | 165 | 0 | 0 | 1 |
| store | 3 | 29 | 0 | 0 | 0 |
| cli | 9 | 115 | 0 | 0 | 0 |
| git | 13 | 143 | 0 | 0 | 0 |
| reviewfile | 14 | 153 | 0 | 0 | 0 |
| findings | 31 | 358 | 0 | 0 | 0 |
| jobs | 13 | 124 | 0 | 0 | 0 |
| index | 17 | 147 | 0 | 0 | 0 |
| graph | 16 | 147 | 0 | 0 | 0 |
| analyse | 13 | 241 | 0 | 0 | 0 |
| overlay | 10 | 139 | 0 | 0 | 0 |
| ai | 29 | 281 | 0 | 0 | 0 |
| mcp | 38 | 441 | 0 | 0 | 0 |
| workflows | 47 | 419 | 0 | 0 | 0 |
| app | 86 | 627 | 0 | 0 | 0 |
| **Total** | **349** | **3,529** | **0** | **0** | **1** |

- **Frontend:** Vitest 47 files, 559 tests passed. Playwright 14 passed with one worker and no retry used (`bundle`, `code-smoke`, `csp`, `diff-smoke`, `theme`).
- **Lint steps:** `yarn lint`, `prettier`, `ts-lint`, `lint:openapi`, `check-csp` and the MCP schema check exit 0.
- **Bundle:** entry 787.08 kB (609 kB at M3b), Monaco in a lazy 3,280.52 kB chunk.
- **First frontend attempt failed for an environment reason:** I had copied `frontend/node_modules` from the main checkout, which lacks `@radix-ui` and `@primer/octicons-react`. Three Vitest files could not import and the build failed. After the offline install everything passed. `bin/check` installs first, so the gate is not affected.
- The repository's own XML still dates from the M3b review. This wave's code has not been built in the main checkout.
- No run timed out or needed a second try.

## Not checked

- **`rebase_check.sh` itself.** It lives under a `~/.claude*` path. So I cannot say what exit 0 promises, whether it compares the head sync pinned or fetches its own, or whether exits 1 and 2 are also its error exits. The carry handler adds no check of its own beyond the stored verdict. A cheap independent check (patch ids of the two ranges through `GitObjects`) would remove this dependency.
- **The real linter and skill.** No `skillTest`. A carried file and a `human pass` with no rows have only been judged by test doubles.
- **Netspring and the corpus.** How often reviews have no finding ID (UX1-1), whether PRs get merges from master (UX2-1), how large a rebase's direct diff is (UX2-4), whether a whole-commit graph diff passes 20 s, prune duration, real paths for the layer rules.
- **The user's overlay repository.** Aliases in the real `global-index.yaml`, parameter and constructor spelling.
- **Anything live.** No `claude` run: how real streams order blocks against tool results, what `num_turns` counts, the share of output tokens in a real review's cost, how a model reads the quoted addendum text.
- **The installed app.** Not touched. It predates the wave, so nothing here runs yet. V011, the jobs V2 and the findings V10 migrations were run on test databases only.
- **UX-7 (`139bd64`).** Merged during the review. Whether its dialogs send `head` (UX3-1) and how it handles the missing trace endpoint are not checked.
- **A REVIEW job end to end for UX3-1,** SSE under a stalled client, a very large draft PUT against real Tomcat limits, the draft store over real git.
- **Browsers other than Chromium,** macOS key labels, screen readers, the age of the three new dependency versions.
- **`bin/check` and `bin/check-ownership` as such.** I ran the gate's parts one at a time and checked ownership with my own script.
- **`fixtures/verify.sh` in full.** It runs the skill's scripts. Only its overlay block was run.

## Verdict

- **FIX-22: sound with fixes.** 25 of 30 rows fixed and pinned, 5 partly. Fix F22-1 before drafts of a stopped review are edited and a new review started in its place. The rest is low.
- **FIX-23: sound.** Every item fixed, 29 of 29 mutations caught. Four low findings.
- **ANA-1: sound structure, pairing not ready for its consumers.** Deterministic and honest about a side that is not indexed. ANA1-1 to ANA1-5 each give a wrong or missing symbol on input a normal PR produces. Fix them and ANA1-6 before ANA-2 and ANA-3 build on it.
- **OVL-1: sound defences, three fixes before wiring.** Links, paths and parsers hold. OVL1-1 to OVL1-3 let one file or one long symbol stall or crash the reader, and OVL1-4 gives wrong staleness with mixed hashes. Fix before APP-7.
- **UX contract commit: sound.** Small drift only.
- **UX-1: the security side is sound, the feature is not ready to ship.** No wrong carry and no race found. Fix UX1-1, UX1-2 and UX1-3 first, and add a real-linter test.
- **UX-2: the security side is sound, the facts are not yet trustworthy.** Fix UX2-1 and UX2-2 before UX-9 builds its panel on `/since`.
- **UX-3: status and tree sound, history weak.** Fix UX3-1 and close the two `next` dead ends (UX3-2, UX3-3) before UX-9 builds buttons on them.
- **UX-4: sound.** Cleaning, bounds, path hiding and replay hold. The two mediums are about the cost numbers.
- **UX-5: sound as a store and endpoint, not yet as the base of UX-10.** No GitHub path, atomic versions, limits hold. UX5-1 to UX5-4 need store and contract changes first.
- **UX-6: sound foundation.** CSP, text sinks, links and the lazy Monaco hold. Fix UX6-1 and UX6-2 now, since UX-7 and UX-8 are opening dialogs and adding screens on it.
- **Coordinator commits: sound.** `bin/build-slot` does its job in normal use. CO-1 is a narrow race with a two-line fix. Give X-1 an owner.

Scratch material (the queue, logs, overlays, mutation and scratch tests, the eleven pass reports) is in `/private/tmp/claude-502/-Users-joao-rodrigues-IdeaProjects-skeptic/c8015f0c-9059-4e46-a4da-0666e77dc0f3/scratchpad/uxa` (`reports/`, `agents/<pass>/`, `lead/`).
