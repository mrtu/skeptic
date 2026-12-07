# Wave 4 review

Scope: `d716fec^..f25966f` on `master`, read at `cc4146d`. I read the four fix commits against the wave 3 review and the briefs, ran the full Gradle gate with `cleanTest` and the `workflows` skill test, and ran two git experiments in a scratch directory. Nothing in the repository was changed.

- **Confirmed by running** means a Gradle run or an experiment showed it.
- **Confirmed by reading** means the path was traced in code but not executed.
- **Suspicion** means it could not be proved either way.

All 37 wave 3 findings were assigned and are fixed or closed as the brief asked, most with a test that reproduces the scenario. No blocker or high finding is new. Three things matter most:

- **MCP tokens expire on the wall clock while the run's deadline is now monotonic (X4-1, medium).** After the Mac sleeps mid-review, the run goes on with every MCP call refused.
- **A finding promoted without a submission inherits the anchors of an earlier run that promoted nothing (F9-1, medium).** This is what is left of F5-1.
- **A canary stopped by a shutdown is stored as a failure and is never run again at start-up (F10-1, low).** It matters for the install step of the exit check.

## Fix verification

I could not mutate the code, so "fails without the fix" is judged from what each test asserts. The tracker's coordinator mutations were not reproduced.

### Wave 3 findings

| Review | ID | Verdict | Evidence |
|---|---|---|---|
| 3 | F1-1 | fixed | `RepoPath` holds a backslash. `repoPathHoldsABackslashAsAnOrdinaryCharacter`, `GitContract.aBackslashInAFileNameIsAnOrdinaryPath`, `SyncMcpSeamTest.aPathWithABackslashNeitherFailsTheSyncNorAnyReadTool`. A newline in a name is the same class, see F7-2 |
| 3 | F1-2 | fixed | `CatFileBatch.java:33` matches the header by pattern. `GitContract.aMissingPathWithSpacesIsAbsentNotAnError`, `SyncMcpSeamTest.gitsRefusalsBecomeTheContractsToolErrors` |
| 3 | F1-3 | fixed | `GrepFailedException`. `exitOneIsNoMatchAndEveryHigherExitIsATypedFailure`, `GitContract.grepAtAnUnknownCommitIsAFailureNotAnEmptyResult` |
| 3 | F1-4 | partly fixed | Survivors are force-killed after the grace: `terminateKillsAChildThatIgnoresSigtermAfterItsParentObeyed`, `aTimeoutKillsAChildThatIgnoresSigtermAfterItsParentObeyed`. `core.process` Javadoc still says "process group", and `stdoutFile` and `start()` have no cap. Both are tracker follow-ups |
| 3 | F1-5 | partly fixed | 16 MiB cap in `RealDiffSource`, mapper cache bounded by bytes: `aDiffBiggerThanTheWholeCacheBudgetIsNotKept`, `theCacheEvictsByBytesBeforeItIsFullByCount`. The two PR diff caches are bounded by count only (F7-3) |
| 3 | F2-1 | fixed | `PreviousHead.fetch` on its own, exit 2 recorded. `aPreviousHeadGitHubNoLongerServesIsRecordedAsUnreachableAndTheSyncGoesOn`, `aRebaseCheckThatFailsOtherwiseStillFailsTheSync` |
| 3 | F2-2 | fixed | `--base` on `review` and `sync`. `baseNamesTheBaseBranchOfTheSync`, `reviewPassesTheBaseBranchToItsSyncOnly` |
| 3 | F2-3 | fixed | `recorded: false` and a note, contract text updated. `aCheckWithNoRecordedExcerptSaysSoExplicitlyNotAnEmptyLog` |
| 3 | F2-4 | fixed | `callsPastTheRecordedDuplicatesAreLoggedAsRepeats`, `contracts/replay-format.md`. No Java code reads `replay-repeats.jsonl` yet, so nothing shows it |
| 3 | F3-1 | fixed | `EreCheck` is gone. `aPatternGitRefusesIsInvalidPatternWithGitsReasonNotAnEmptyResult`, `aSearchThatCouldNotRunIsUnavailableAndSaysItIsNotAnEmptyResult`. Residual in F7-1 |
| 3 | F3-2 | fixed | `ScopeFiles.DiffUnavailable`, 60 s failure cache. `aDiffThatTimedOutOrIsOverTheCapIsUnavailableAndIsNotRunAgainByEachCall`, `aFailedDiffIsRememberedForTheTtlThenComputedAgain` |
| 3 | F3-3 | fixed | `aLoneOversizedItemBecomesAStubWithItsIdAndTitleNotAnEmptyArray`, `factsWithOneHugeObjectPayloadKeepTheFactThroughTheTool` |
| 3 | F3-4 | fixed | `aLargeObjectOutsideAnyArrayIsMadeAStubAndItsSiblingsStay`, `anErrorEchoingTheAgentsInputFitsTheBudgetThroughTheRegistry` |
| 3 | F3-5 | fixed | Caps counted in the store: `LiveSubmissionTest.theFindingCapIsPerJobAndSurvivesARestart`, `theHintCapIsPerJobAndSurvivesARestart`. The mcp side is latent, see F7-4 |
| 3 | F3-6 | fixed | `unicodeLineSeparatorsBidiControlsAndZeroWidthCharactersAreRejected`, `visibleNonAsciiCharactersStayValid` |
| 3 | F4-1 | fixed | Recorded groups, seen descendants and a run-root sweep. `aProcessThatCallsSetsidAndDoubleForksDiesWithTheRun`, the three `anEscapee...` tests, `LeftoversTest` (5 tests). A `live` test exists and its cost is in `docs/COSTS.md`. I did not run it. The documented residual is narrow |
| 3 | F4-2 | fixed | Watchdog in `ProcessGroups.WRAPPER`. `claudeAndItsGroupDieWhenTheJvmDiesWithoutClosingAnything` kills a stand-in parent with SIGKILL. A real JVM was not killed in a test. Residual in F8-2 |
| 3 | F4-3 | fixed | `theMaximumDurationIsMeasuredOnTheMonotonicSourceNotTheWallClock`. It opened X4-1 |
| 3 | F4-4 | fixed | `#!/bin/bash -p`. `theShimsCanaryProbeConnectsWhenRunThroughItsShebang`, `aBashEnvFromTheAgentIsNotRead` |
| 3 | F4-5 | fixed | Secure directory stream with a file-key check on `work`. `aReviewDirectorySwappedForALinkAfterTheCheckIsNotFollowed`, `aWorkDirectorySwappedForALinkAfterTheCheckIsNotFollowed` |
| 3 | F4-6 | fixed | `aClaudeThatCannotBeExecutedFailsToLaunch`, `aMissingExecutableIsReportedByTheWrapperWithItsOwnExitCode` |
| 3 | F5-1 | partly fixed | A merged finding no longer changes live: `aReReviewThatSubmitsAChangedFindingAndDoesNotPromoteLeavesThePromotedFindingAlone` over three endings, and `LiveSubmissionTest` (first three tests). Live drafts of a run that promoted nothing still reach a later promoted finding (F9-1) |
| 3 | F5-2 | fixed | `gitIsReadOutsideTheStoresTransactionAndTheDiffOncePerPair` |
| 3 | F5-3 | fixed | `aQueueStillClosingAfterItsHeadStartDoesNotHoldBackTheProcessOwners`, `theAppWaitsAtMostFiveSecondsForTheQueueBeforeStoppingProcesses`, `ExitTimeOut` 45 in the plist. launchd itself was not exercised |
| 3 | F5-4 | fixed | `anErrorFromAnAiHandlerFailsTheJobAndTheWorkerRunsTheNextJob`, `anErrorFromADeterministicHandlerFailsTheJobAndBothWorkersGoOn` |
| 3 | F5-5 | fixed | `theLedgerUsesTheCapItIsGiven`, `JobsWiringTest.theCostCapIsTheConfiguredOne`. The shipped cap is now a real 10 USD, see the verdict |
| 3 | F5-6 | fixed | `aTokensShareGoesWithItsLastCall`, `aNewRequestAfterACancelCreatesAJobThatRunsOnlyOnceTheCancelledHandlerReturned`, `recoveryLeavesAiJobsInterruptedWhenTheirHandlerIsNotRegistered` |
| 3 | F6-1 | fixed | `anAiJobInterruptedByAShutdownResumesThroughTheQueueWithTheNextAttempt`, `InterruptedReviewResumeTest.anInterruptedReviewResumesThroughTheApiAfterARestart` with two real contexts. Edge in F9-2 |
| 3 | F6-2 | fixed | `closingStopsARunningCanaryAndRefusesNewRuns`, `aCanaryRunIsStoppedAfterItsShortLimit`. Side effects in F10-1 and F10-2 |
| 3 | F6-3 | fixed | `theStartUpRunIsOnlyForACliWithNoResultYet`, `aFinishedRunLeavesItsResultAndNoRunDirectory` |
| 3 | F6-4 | partly fixed | `aMergeThatFailsAfterThePromotionNeedsAttentionNamesTheFileAndIsMergedAtTheNextStart`, `aPromotedFileChangedBeforeTheNextStartIsNotMergedThen`. A cancel after promotion still leaves a `CANCELLED` job with a promoted file. The tracker says so. More in F9-3 |
| 3 | F6-5 | fixed | No `preflight-api` left in `bin`, `ops` or main code. `preflightOnAnAppThatDoesNotServeItSaysTheAppIsTooOld` |
| 3 | F6-6 | fixed | `ReviewParamsTest.anUnknownKeyIsRefusedAndNamed` |
| 3 | F6-7 | fixed | I matched each of the four commits' files against its brief's `owns` list: nothing outside (confirmed by running) |
| 3 | X1 | fixed | `ReReviewRecordingTest` replays the real `rebase_check.sh` through the shim with no misses, from the reviews directory and from `oldBase` and `oldHead`. `syncReadsThePreviousReviewFromTheReviewsDirectory` |
| 3 | X2 | fixed | `SyncMcpSeamTest` (3 tests): a real sync, real git, every read tool against its output schema |
| 3 | X3 | fixed | Contract text matches the filter. `anyLoopbackPortPassesButAPageOnAnotherLocalPortIsRefused` |

### Earlier findings that wave 3 left open

| Review | ID | Verdict | Evidence |
|---|---|---|---|
| 2a | G1, W2, W5, M7, X1 | fixed | Through F1-1, X1, F2-3, F3-1 and X2 above |
| 2a | M5 | fixed | `SyncMcpSeamTest` reads `github_pr` from a snapshot that sync's own parser wrote, with one failing check |
| 2a | X5 | not assigned | The null-payload check in `FactsHandler` is unchanged |
| 2b | A2 | fixed | Through F4-1 |
| 2b | A7 | fixed | `canarySettle` and the five-argument constructor are gone from `RunnerOptions` |
| 2b | A9 | partly fixed | The key covers the wrapper: `theKeyCoversTheWrapperClaudeStartsUnder`. `PreflightCanary.run` still takes any `RunDirectory` |
| 2b | J4 | not assigned | Unchanged |
| 2b | P2 | not assigned | Overlay tools stay off (`McpWiring.java:130` passes `false`). M4 follow-up |
| 2b | X1, X3 | fixed | Through F6-2 and F4-3. The `nanoTime` in `McpProtocol` is a log duration |
| 2c | W2, W3, C3 | fixed, W2 partly | Through F5-1, F6-1 and F6-2 |
| 2c | W8 | partly fixed | The README has a review section and the 30-day expiry exists (`RunDirectoryCleanupTest`, 9 tests). `PARSE_FAILED` still has no test |

## New findings

### FIX-7 - git, cli, mcp

**F7-1 - low - a multi-line grep pattern with a bad line reads as "unavailable, try again"**
- **Where:** `modules/git/src/main/java/dev/joao/skeptic/git/internal/RealGitObjects.java:328`
- **Defect:** the regex error is recognised only when git's message quotes the whole pattern.
- **Scenario:** the agent greps `x\n*y` → git answers `fatal: -e option, '*y': repetition-operator operand invalid`, which names one line of the pattern → the prefix test fails → `FAILED` → `unavailable` with "try again". The agent retries a pattern that can never work.
- **Fix:** match `fatal: -e option, '` or `command line, '` without the pattern, or refuse a newline in `validateGrepPattern`.
- **Confirmed:** git's message by running (git 2.56.1). The mapping by reading.

**F7-2 - low - a newline in a file name is a valid `RepoPath` that the blob reader throws on**
- **Where:** `modules/git/src/main/java/dev/joao/skeptic/git/internal/CatFileBatch.java:79`, `modules/core/src/main/java/dev/joao/skeptic/core/model/RepoPath.java:17`
- **Defect:** `RepoPath` now claims to hold every path git can store, but `blob` and `blobSize` throw `IllegalArgumentException` for one with a newline or carriage return.
- **Scenario:** a PR adds a file named `new\nline.txt` → the diff parses it (`"b/new\nline.txt"`) → any `blob(commit, path)` on that path throws. Today only `RealLineMapper.map` and the run directory's addendum read blobs by a path from git, and MCP refuses such paths from the agent, so the reach is small. It is F1-1 with another character once M2 remaps anchors.
- **Fix:** answer "missing" for a name the batch protocol cannot carry, or read it with a one-off `git cat-file blob`. Add the case to `GitContract`.
- **Confirmed:** the diff header by running. The throw by reading.

**F7-3 - low - the two PR diff caches are bounded by count only, and hold the same diff twice**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/submit/DiffCache.java:58`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/CachedDiffs.java:14`
- **Scenario:** F1-5 asked for a byte-bounded cache. The mapper got one. A review of a PR with a 15 MiB diff parses it once in `mcp` and once in `findings`, and up to 8 plus 4 such diffs stay on the heap of the JVM that serves the UI.
- **Fix:** share one cache bean with the mapper's weight function.
- **Confirmed:** by reading.

**F7-4 - low - the mcp finding quota counts a resubmitted id twice after a restart**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/submit/FindingQuota.java:58`, `modules/mcp/src/main/java/dev/joao/skeptic/mcp/submit/StoredCounts.java:10`
- **Scenario:** with real stored counts, a job that stored 150 findings restarts and resubmits 50 of them → each counts as new on top of the 150 → `FULL` at 200 while the store holds 150. Latent: the app passes `StoredCounts.NONE` (`McpWiring.java:130`) and the store's own cap is the real one. The `StoredCounts` Javadoc still says the sink "has no count yet".
- **Fix:** drop `StoredCounts` and the quota's `stored` argument, or have it return the stored ids.
- **Confirmed:** by reading.

### FIX-8 - runner, canary, shim, sync

**F8-1 - low - the run-root sweep can kill a process of the user**
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/runner/Leftovers.java:161-222`
- **Defect:** any process whose arguments or working directory name the run root is killed unless one of its ancestors is older than the run.
- **Scenario:** the user starts a terminal app during a two-hour review and runs `tail -f ~/.skeptic/runs/<job>/claude-stderr.log` → every ancestor below launchd is younger than `claude` → SIGKILL when the run ends. On a resume where `claude` exits before the first sample, "the run's start" falls back to the run root's creation time (`:178`), which can be days old.
- **Fix:** kill only processes that are also inside the sandbox or whose parent is launchd, or log the candidates and kill only those with a working directory under `repo/` or `work/`.
- **Confirmed:** by reading.

**F8-2 - low - a process that left the group survives a JVM death and is never swept later**
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/runner/ProcessGroups.java:48-61`, `Leftovers.java:201`
- **Defect:** the watchdog kills only `claude`'s group, and no sweep runs at start-up. On a resume the old escapee is older than the new `claude`, so `startedWithTheRun` spares it.
- **Scenario:** the agent's Bash runs `setsid` and double-forks, then the JVM is killed → the escapee lives on in `work/`, through the resume of that job as well. It is still sandboxed, and the snapshot checks still hold.
- **Fix:** sweep each `INTERRUPTED` run's root in `markInterruptedRuns`, with the run root's creation time as the start.
- **Confirmed:** by reading.

### FIX-9 - findings, jobs, review handler

**F9-1 - medium - a promoted finding inherits anchors, flow and `introduced` from a run that promoted nothing**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/FindingMergerImpl.java:97`, `:181`, `:195`, `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/SqliteFindings.java:148`
- **Defect:** a live draft row outlives its job. The merger reuses its key for a file finding with the same id and replaces anchors only when the merging job submitted that id.
- **Scenario:** review A submits `B1` live with anchors and flow, then is cancelled or ends needs-attention → the draft stays. Review B is promoted with `B1` in its file but never calls `submit_finding` for it → the row becomes `OPEN` with the file's title, and keeps A's anchors, flow and `introduced` (`COALESCE`), checked at A's head. The drafts of A also stay in `findings(pr)` for good.
- **Fix:** have the merger clear anchors, flow and `introduced` of a `FILE_ONLY` finding whose row was a live draft of another job, and delete a job's unmerged drafts when it ends without promoting.
- **Confirmed:** by reading. No test covers a draft left by another job.

**F9-2 - low - a job marked INTERRUPTED whose handler then finishes can only be "resumed" into FAILED**
- **Where:** `modules/jobs/src/main/java/dev/joao/skeptic/jobs/internal/JobQueueImpl.java:603`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/review/ReviewHandler.java:280`
- **Defect:** `close()` marks the job `INTERRUPTED` first, and `end()` never replaces that status with the handler's real outcome.
- **Scenario:** the app stops while a review is between the promote check and the end of the merge → the file is promoted and merged, `review_run` says `SUCCEEDED`, the job says `INTERRUPTED`. After the restart, resume answers 202, the handler finds a run that is not resumable and the job ends `FAILED: ALREADY_RAN`. The same holds for a handler that ends needs-attention during shutdown. The window is a few seconds of lint, promote and merge.
- **Fix:** at start-up, set the job's status from a `review_run` that reached a terminal status, or let `end()` replace `INTERRUPTED` when the handler returns a terminal outcome of its own.
- **Confirmed:** by reading.

**F9-3 - low - loose ends of the re-merge**
- `ReviewHandler.java:201-215`: a promoted file that changed is skipped with a warning at every start for ever, since `merged_at` stays null.
- `ReviewHandler.java:219-221`: after a successful re-merge the job stays `NEEDS_ATTENTION: MERGE_FAILED`, and `review-merged` is emitted after the job's terminal event.
- `ReviewHandler.java:660-665`: a JVM death between `promote` and `recordPromotion` leaves a promoted file the store never learns of. Resuming that job then ends `PROMOTION_CONFLICT` against its own file.
- **Fix:** record a "superseded" mark for a changed file, update the job's reason after a re-merge, and record the intended promotion before writing the file.
- **Confirmed:** by reading.

**F9-4 - low - dispositions are still live and read across jobs**
- **Where:** `SqliteFindings.java:213`, `:351`
- **Scenario:** on a re-review the agent submits `FIXED` for `B1`, then the job is cancelled → `latestDispositions(pr)` returns it, as it takes the newest job's row whether or not that job promoted anything. This is F5-1's class for dispositions. Latent: nothing in main code reads `latestDispositions` yet.
- **Fix:** join `review_run.merged_at`, or copy dispositions in the merger.
- **Confirmed:** by reading.

**F9-5 - low - the cleanup deletes the run directory of a job that can still be resumed**
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/cleanup/RunDirectoryCleanup.java:146`
- **Scenario:** a `BUDGET_EXCEEDED` or `INTERRUPTED` review is 31 days old → its directory is deleted → the API still accepts a resume, which fails on a missing `control/previous.md` or session.
- **Fix:** refuse to resume a job whose run directory is gone, with a reason code.
- **Confirmed:** by reading.

### FIX-10 - app, CLI, ops

**F10-1 - low - a canary stopped by a shutdown is stored as a failed result and never retried at start-up**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/preflight/PreflightService.java:149`, `:212`, `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/canary/CanaryProbe.java:97`
- **Defect:** a killed run fails `run-succeeded` and is recorded like a sandbox failure. Start-up now runs the canary only when no result exists.
- **Scenario:** `ops/install.sh` starts the app, the start-up canary begins, and the app is restarted within that minute (a second install, a logout) → the ledger holds a failure → every later start skips the canary and refuses reviews until someone runs `bin/skeptic preflight`. The same follows a canary cut at the five-minute limit. `closingStopsARunningCanaryAndRefusesNewRuns` asserts the failed result.
- **Fix:** don't record a run that ended `RUNNER_CLOSED`, cancelled or `TIMEOUT`, or count only results with a completed run in `firstRunReason`.
- **Confirmed:** by reading.

**F10-2 - low - closing the pre-flight runner disables its own leftover kill**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/preflight/StoppableProcesses.java:32`, `:81`
- **Scenario:** after `close()`, `run()` refuses every command, so the canary run's `kill`, `ps` and `lsof` all fail silently. `claude`'s group still dies, because the stdin pipe closes and the watchdog fires. A process that left the group is not swept.
- **Fix:** refuse only `start()` after close, or let `/bin/kill`, `ps` and `lsof` through.
- **Confirmed:** by reading.

### Cross-cutting

**X4-1 - medium - MCP tokens expire on the wall clock, the run's deadline no longer does**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java:242`, `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/auth/TokenIssuerImpl.java:39`, `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/runner/RunExecution.java:551`
- **Defect:** the token is valid for `maxDuration` from its issue on the `Clock`. FIX-8 moved the run's own `maxDuration` to a source that stops while the Mac sleeps.
- **Scenario:** a review starts, the lid is closed for four hours, the Mac wakes → the run still has nearly all of its three hours, but its token has expired → `source`, `grep` and every `submit_finding` are refused for the rest of the run. The agent keeps spending and may still write a review file that passes lint, built without the read tools and with no submissions.
- **Fix:** expire tokens on the same monotonic source, or don't expire a job token at all and rely on the revoke in `JobToken.close()`, which every path already reaches.
- **Confirmed:** by reading. An interaction between FIX-8 and the FIX-6 wiring.

**X4-2 - low - nothing reads the replay logs**
- **Where:** `modules/ai/src/main/resources/ai/replay/shim.sh:28`
- **Scenario:** F2-4's point was that a stale replay is invisible in the replay panel. The shim now writes `replay-repeats.jsonl`, but no main code reads it or `replay-misses.jsonl`, so the panel has nothing to show.
- **Fix:** serve both files in the job detail when the panel is wired.
- **Confirmed:** by a grep of main code.

## Security core

- **Sync never runs scripts next to PR content - holds.**
  - This wave changed sync in two places: the previous head is fetched on its own into the main clone, and `rebase_check.sh` exit 2 is recorded.
  - Both keep the no-checkout clone, the guards and the allow-listed environment.
  - The previous SHA from the review file is a typed `CommitSha` before it reaches a refspec, and `oldBase` and `oldHead` from the API are checked as 40 hex characters.
  - `SyncSandboxTest` passed in my run, and so did the real-script `skillTest`.

- **The review run cannot reach real CLIs - holds.**
  - The shim runs under `#!/bin/bash -p`, so `BASH_ENV`, `ENV`, `SHELLOPTS` and exported functions from the agent are ignored.
  - The repeat log interpolates only values the shim validated: the counter is digits only, and argv goes through the same escaping as the miss log.
  - Nothing new is written under `control/`.

- **Only the checked snapshot bytes are promoted - holds for the file, nearly for the store.**
  - The snapshot is now taken through a secure directory stream with a file-key check on `work`, after every leftover is killed.
  - A live submission no longer changes a merged finding.
  - Gaps: draft rows from a run that promoted nothing (F9-1) and live dispositions (F9-4, latent).

- **Tokens are scoped and revoked - holds.**
  - Nothing changed in issue or revoke. The canary gets a literal that was never issued.
  - A job's MCP share is now freed with its last call.
  - X4-1 is an availability fault, not a hole: the token dies early, never late.

- **Processes die with the run and with the app - holds, with two residuals.**
  - With the run: group kill, recorded groups, seen descendants, then the run-root sweep.
  - With the app: process owners close at most 5 s into shutdown, and the watchdog kills `claude`'s group when the JVM's pipe closes, on SIGKILL too.
  - The pre-flight's `claude` is now stopped, and limited to five minutes.
  - Residuals: a process that left the group outlives a JVM death (F8-2), and the documented case of one that also left the run root within one 500 ms sample.
  - The sweep errs the other way once (F8-1).

- **Browsers cannot reach `/api` or `/mcp` by any path encoding - holds.**
  - The filters did not change in this wave.
  - The contract text now says what they do.
  - `anyLoopbackPortPassesButAPageOnAnotherLocalPortIsRefused` pins the one case the old text got wrong.
  - `POST /api/jobs/{id}/resume` and `POST /api/preflight` sit behind the session token as before.

## Test counts observed

From `modules/<m>/build/test-results/*/*.xml`, after `CI=true ./gradlew cleanTest check --continue` (build successful, 7 min 8 s) and `:workflows:skillTest --rerun`. Every module was re-run.

| Module | Suites | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| core | 9 | 145 | 0 | 0 | 1 |
| cli | 8 | 106 | 0 | 0 | 0 |
| git | 11 | 131 | 0 | 0 | 0 |
| ai | 27 | 261 | 0 | 0 | 0 |
| mcp | 30 | 309 | 0 | 0 | 0 |
| jobs | 8 | 98 | 0 | 0 | 0 |
| findings | 6 | 69 | 0 | 0 | 0 |
| workflows | 18 | 159 | 0 | 0 | 0 |
| app | 49 | 363 | 0 | 0 | 0 |
| analyse | 8 | 54 | 0 | 0 | 0 |
| reviewfile | 5 | 51 | 0 | 0 | 0 |
| store | 2 | 26 | 0 | 0 | 0 |
| graph, index, overlay | 1 each | 22 each | 0 | 0 | 0 |
| workflows (`skillTest`) | 1 | 2 | 0 | 0 | 0 |

The counts match the tracker except core (145 against 143) and ai (261 against 258). The one skip is the same assumption on the fake process runner as in wave 3. No flaky failure appeared in one run. `node contracts/validate-mcp-schemas.js` passed.

## Not checked

- **`bin/check` in full:** only the Gradle half ran. The boot jar, frontend lint, prettier, Playwright and the OpenAPI lint were not run.
- **"Fails without the fix":** I was not allowed to edit, so no mutation was run. Verdicts rest on what the tests assert.
- **Live behaviour:** no `claude`, `gh` or network. Unverified: the `live` detached-process test, how the real CLI groups its Bash children, and that the wrapper's `/dev/null` stdin suits every CLI version.
- **A real install:** nothing was installed. launchd's `ExitTimeOut`, the 5 s head start under a real SIGTERM and the watchdog under a real JVM kill are argued from code and from the stand-in test.
- **Sleep:** that `System.nanoTime()` stops while the Mac sleeps is taken from the FIX-8 comment. X4-1 depends on it.
- **F9-1 and F9-2:** traced in code, not reproduced. A harness needs SQLite and the Spring context, which I could only build inside the repository.
- **`ai` skill test and `reviewfile` corpus test:** their XML is from 4 December and was not re-run.
- **The frontend:** not read. Whether the UI shows `DRAFT` findings differently is unknown.

## Verdict

M1's code is ready for the exit check. Nothing found in this wave blocks a real install, the pre-flight canary or three real reviews, and the two items that kept re-reviews out of the wave 3 verdict (X1 and F5-1) are closed for the paths a normal re-review takes.

- **Decide before starting:**
  - The cost cap is now really 10 USD per PR head (`application.yaml:26`), below the 20 USD type budget. A review that reaches it ends `BUDGET_EXCEEDED` and cannot resume, since a resume needs 1 USD left. Raise `skeptic.cost-cap` or accept that.
  - Let the start-up canary finish before any restart, and run `bin/skeptic preflight` if reviews are refused after an install (F10-1).
  - Keep the Mac awake during the three reviews, or fix X4-1 first.
- **Watch during the exit check:**
  - Stray processes after each run and after a restart (F8-2), and anything of yours that names a run directory (F8-1).
  - The re-review: that `rebase_check.sh` replays with no miss on a real PR, and that `replay-repeats.jsonl` stays empty.
- **Fix before M2 builds on the findings store:** F9-1 and F9-4, then F9-2 and F7-2. The rest are low and can ride with the next package that touches each module.
