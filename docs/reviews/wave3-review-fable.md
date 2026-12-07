# Wave 3 review

Scope: `545a864^..d82f74b` on `master`, read at `3c3b0ae`. I read the six fix commits against the three earlier reviews and the briefs, ran the Gradle gate and the `workflows` skill test, and ran throwaway experiments under a scratch directory. Nothing in the repository was changed.

- **Confirmed by running** means a Gradle run or an experiment showed it.
- **Confirmed by reading** means the path was traced in code but not executed.
- **Suspicion** means it could not be proved either way.

Most of the 97 earlier findings are fixed with a test that reproduces the scenario. The sync blocker (2a W1) is fixed and I found no route around it. Four things matter most:

- **Re-reviews still miss `rebase_check.sh` in the app (X1, high).** The handler fix for 2a W2 is right, but the app never gives sync a previous review, so nothing is recorded.
- **A live `submit_finding` overwrites an already promoted finding (F5-1, high).** This reopens 2c W2 for re-reviews.
- **A process that leaves `claude`'s process group survives the run (F4-1, medium, confirmed by running).**
- **`claude` now sits outside the JVM's process group (F4-2, medium, suspicion).** A JVM that dies without `close()` may leave it spending.

## Fix verification

### Wave 2a

| Review | ID | Verdict | Evidence |
|---|---|---|---|
| 2a | G1 | partly fixed | `café.txt` now parses: `DiffParserGoldenTest` (`non-ascii.diff`, `tabInPathIsDecoded`, `quoteInPathIsDecoded`), `DiffGoldenTest.quotedPathsThroughRealGit`. A backslash in a file name still makes the whole diff throw (F1-1) |
| 2a | G2 | fixed | `RealLineMapper.java:56` catches only `UnknownCommitException`. `anotherFilesNonAsciiPathDoesNotMakeEverythingUnmappable`, `aTimeoutPropagates`, `aMalformedDiffPropagates` |
| 2a | G3 | fixed | Bytes decoded as UTF-8. `renamedNonAsciiFileKeepsBothPathsDecoded`, `renamedNonAsciiFileThroughRealGit` |
| 2a | G4 | fixed | Paths from `rename`, `---` and `+++` lines. `directoryEndingInBIsNotSplitOnTheHeader`, `ambiguousHeaderIsAnErrorNotAGuess`. Mode-only and binary entries with a space in the path were run through real git |
| 2a | G5 | fixed | `src/test/resources/diff/*.diff` come from `generate.sh`. `DiffParserGoldenTest` asserts whole `FileDiff`s |
| 2a | G6 | fixed | `LineMappingPropertyTest.everyUnchangedLineMapsExactlyAndNoChangedLineMaps`, with insertions and a printed seed |
| 2a | G7 | fixed | `aChangedBinaryFileMapsNothing`, `theDiffForAPairIsComputedOnce`, `theCacheIsPerPairAndBounded` |
| 2a | A1 | fixed | `StreamParserHardeningTest.aLongRunOfBlankLinesParsesWithoutRecursion` |
| 2a | A2 | fixed | 32 MiB line cap and a 4 KiB excerpt. `anOverlongLineIsSkippedWithABoundedExcerptAndOffsetsStayRight`. The "Missing 'type'" problem still carries the whole line |
| 2a | A3 | fixed | Exact built-in and `skeptic` tool sets, no other server. `aBuiltinToolNotAskedForFails`, `anyOtherMcpServerFailsWhateverItsStatus`, `aBuiltinToolNotAskedForAbortsTheRun` |
| 2a | A4 | fixed | `fixtures/stream-json/mcp-connected.jsonl`: `skeptic` connected, 12 tools, one `github_pr` call, no expected failures. Grep for personal data was clean. Cost is in `docs/COSTS.md:46`. An array-shaped MCP result is still unseen |
| 2a | A5 | fixed | `arrayShapedToolResultContentIsJoined`, `thinkingAndUnknownAssistantBlocksAreKept` |
| 2a | A6 | fixed | `oddShapedValuesDoNotTurnAValidLineIntoInvalidJson` |
| 2a | A7 | fixed | `aFailedWriteLeavesNoIndexEntry`, `invalidUtf8IsWrittenAsTheRawBytes` |
| 2a | A8 | fixed | Fixtures README corrected |
| 2a | M1 | fixed | `blobSize` before `blob`, grep streamed with `--max-count` and killed at the limit. `sourceRefusesABlobOverTheLimitWithoutReadingIt`, `stopsReadingAndKillsGitAtTheLimit` |
| 2a | M2 | fixed | `RegistryNeverThrowsTest` (4 tests, with the `a:b.txt` case). `grepReturnsPathsWithColonsSpacesAndNonAsciiAsTheyAre` |
| 2a | M3 | fixed | 64 KiB budget in the registry for every success. `OutputBudgetTest`. Holes in F3-3 and F3-4 |
| 2a | M4 | fixed | `SchemaConformanceTest.everyToolSucceedsOnTheFixtureAndItsOutputMeetsTheSchema`, with a full fixture |
| 2a | M5 | partly fixed | `githubPrCountsUpperCaseStatusesFromPrContextScript`. The fixture is parsed by `mcp`'s own `PrContextFixture`, not by sync's `SnapshotParser`, so it is not cross-module |
| 2a | M6 | fixed | No `latest(` call left in `mcp` main code. `snapshotToolsRefuseAnotherHeadOfThePr`, `factsRefuseAnotherHeadOfThePr` |
| 2a | M7 | partly fixed | `ci_log` flag, phantom line, out-of-range `from` and `github_checks` are fixed with tests. Invalid regex is only half done (F3-1) |
| 2a | W1 | fixed | `RecordingClone` uses `--shared --no-checkout`, and `requireNoWorkingTree` runs before every script. `SyncSandboxTest.plantedPythonModulesNeverRunDuringSync` is in the default gate. The real-script test is tagged `skill` and passed in my run |
| 2a | W2 | partly fixed | The handler records the agent's arguments (`aReReviewRecordsRebaseCheckWithTheAgentsArgumentsFromTheReviewFile`). The app never supplies a previous review (X1) |
| 2a | W3 | fixed | `anUnconfiguredLinearIsRefusedInsteadOfFoundFurtherDownPath`, `anUnconfiguredLinearGetsAStubThatRefusesEveryCall` |
| 2a | W4 | fixed | `aStackedPrIsPinnedToItsOwnBaseBranchNotMaster`, `aBaseBranchOtherThanThePinnedOneFailsAndSavesNothing`. No CLI route to it (F2-2) |
| 2a | W5 | partly fixed | PR number checked (`aSnapshotOfAnotherPrFailsAndSavesNothing`). CI excerpts are still empty and `ci_log` does not say "not recorded" (F2-3) |
| 2a | W6 | fixed | `theFactsPackHoldsTier1FactsFromTheSnapshotAndTheDiff`, `cancelDuringRecordingStopsTheScriptItsChildrenAndTheRecorderAndLeavesNoSnapshot`, `aWriteThroughTheGeneratedGhWrapperIsRefusedAndRecordedAsRefused` |
| 2a | W7 | fixed | `aFailedHeadInsertLeavesNoPrRow`, `aFractionalSecondSortsAfterTheWholeSecond`, `aNewlineInAConfiguredPathCannotAddAShellLine`, `cancelAfterTheScriptExitedWhileAnOrphanHoldsItsOutputStopsWaiting`. V004 backfill run against a hand-made V001 table |
| 2a | X1 | not fixed | No brief lists it as a deliverable. No test syncs a PR with odd paths and then calls the read tools over real git |
| 2a | X2 | fixed | `ProcessSpec.maxOutputBytes`, `ProcessResult.truncated()`. `endlessOutputIsCutAtTheCapLongBeforeTheTimeout`, `truncationTerminatesTheWholeProcessTree`. `RealDiffSource.java:79` refuses a truncated diff |
| 2a | X3 | fixed | Deleted files carry their removed lines in the parser and `InMemoryGit`. `diffIncludesDeletedFile`, `deletedFileCarriesItsRemovedLines` |
| 2a | X4 | fixed | `shim.sh:161-171`, `ShimReplayTest`. `contracts/replay-format.md` agrees |
| 2a | X5 | partly fixed | The conformance test no longer passes a null payload. `FactsHandler.java:80` still checks for one |

### Wave 2b

| Review | ID | Verdict | Evidence |
|---|---|---|---|
| 2b | A1 | fixed | `aResultWithoutSystemInitAborts`, `aRunWhoseChecksNeverRanCannotSucceed` |
| 2b | A2 | partly fixed | `aDetachedProcessDiesWithTheRunAndAPlantedLinkIsNotFollowed` covers a child in `claude`'s group. A child in a new session survives (F4-1) |
| 2b | A3 | fixed | `PositiveControl`, `#!/bin/bash` in `canary.sh`. `aProbeThatCannotConnectFails`. Ran the script under bash (one hit) and dash (blocked). The per-run shim is unchanged (F4-4) |
| 2b | A4 | fixed | `aFileSwappedForALinkAfterTheCheckIsRefusedNotFollowed`. Parent directory residual in F4-5 |
| 2b | A5 | fixed | `aCanaryHitBeforeTheProcessHandleIsStoredStillKillsClaude` |
| 2b | A6 | fixed | `RunOutcome.skippedReviews`, `everyEntryThatIsNotCopiedIsReportedWithItsReason` |
| 2b | A7 | partly fixed | Javadoc and brief amended. `RunnerOptions.java:23-35` still has `canarySettle()` and the five-argument constructor |
| 2b | A8 | fixed | No elapsed-time assertions left in the runner tests |
| 2b | A9 | partly fixed | The key hashes the template, `canary.sh`, `shim.sh` and the argv and env skeleton. `theKeyCoversTheArgvSkeleton`. The perl wrapper text is not in the key, and `PreflightCanary.run` still takes any `RunDirectory` |
| 2b | M1 | fixed | `DiffCache` per (base, head). `DiffCacheTest` (6 tests). Does not cover the findings sink (F5-2) |
| 2b | M2 | fixed | `SubmitInputHardeningTest`, first five tests |
| 2b | M3 | fixed | `overlayLearnFilesMustExistAtHeadOrBase`. The symbol-only limit is documented |
| 2b | M4 | fixed | `maxLength`, pattern or enum on every stored string. `hintsAreCappedPerJob` |
| 2b | J1 | fixed | `aTerminalStatusIsNeverStoredWithoutTheEventThatRecordsIt`, `aJobThatEndsWhileStreamingEndsTheStreamOnlyAfterItsTerminalEvent` |
| 2b | J2 | fixed | `clientsThatStopReadingDoNotHoldUpOtherStreams` |
| 2b | J3 | fixed | `anIdenticalJobThatAnotherRequestCreatedIsAnsweredWith200` |
| 2b | J4 | partly fixed | Events and job lists use `LIMIT`. `SqliteFactsStore.latest` still reads every pack, and `/api/prs` still runs two queries per PR |
| 2b | J5 | not assigned | Covered earlier by APP-6's `RecorderClasspathTest` |
| 2b | P1 | fixed | `oneTokensSlowCallsLeaveTheOtherSlotsToOtherTokens`, `aTimedOutCallSaysItMayStillComplete` |
| 2b | P2 | not assigned | `McpWiring.java:127` still passes `false`. M4 follow-up |
| 2b | C1 | fixed | `cancelDoesNotOverwriteAJobThatEndedBetweenItsReadAndItsWrite` |
| 2b | C2 | fixed | `closeCancelsRunningHandlersAndWaitsForThemToReturn`, `closeInterruptsHandlersThatIgnoreTheCancelAfterTheGrace`. Time bound in F5-3 |
| 2b | C3 | fixed | `workersSkipAJobWhosePrLockIsHeldAndRunTheNextOne` |
| 2b | C4 | fixed | `aCancelledJobWhoseHandlerStillRunsDeduplicates` |
| 2b | note - lock on budget return | fixed | `aReviewWithNoBudgetLeftReleasesThePrLock` |
| 2b | note - ledger only on success | fixed | `JobOutcomesTest`, over the four endings |
| 2b | note - dead jobs block dedup | fixed | `aJobThatEndedDoesNotBlockANewIdenticalOne` |
| 2b | X1 | partly fixed | `closeStopsEveryLiveRunAndRefusesNewOnes`. `ReviewWiring.java:175` registers it. `StopProcessesOnCloseTest` proves the order with fakes. The pre-flight's runner is never closed (F6-2) |
| 2b | X2 | fixed | `LoopbackOnlyFilter.java:55`. `aPeerOnAnotherMachineIsForbiddenWhateverHostItNames` |
| 2b | X3 | partly fixed | Runner deadlines read `Clock` (`theMaximumDurationIsMeasuredOnTheClock`). `McpProtocol.java:166` still uses `System.nanoTime()`, for a log line only |

### Wave 2c

| Review | ID | Verdict | Evidence |
|---|---|---|---|
| 2c | W1 | fixed | `ReviewParamsTest.theJobsParamsChooseTheEffortAndModelOfTheCall`, `theModelMustBeAllowedByTheSettings`. Five efforts are accepted, the brief said four |
| 2c | W2 | partly fixed | Promote at `ReviewHandler.java:615`, merge at `:632`, and the conflict and cancel tests assert an empty store. Those tests make no live submission, and a live `submit_finding` still rewrites promoted rows (F5-1) |
| 2c | W3 | partly fixed | Session stored at `system/init`, stale runs marked, handler resumes (`ReviewInterruptTest`, 7 tests). The queue refuses to resume an `INTERRUPTED` job (F6-1) |
| 2c | W4 | fixed | The cancel test waits for a descendant. `workflows` passed in my run under load |
| 2c | W5 | fixed | `lintFailureIsRepairedByOneResumeThenSucceeds` asserts two tokens, the first revoked |
| 2c | W6 | fixed | `lintReadsACopyOfTheCheckedBytesThatOnlySkepticWrites`, `aLintCopyThatChangesWhileLintRunsFailsTheJob`, `longReasonsAreCut` |
| 2c | W7 | fixed | Budget checked at `:287` before `runs.start`. `theOneRepairIsCountedAcrossAResume` |
| 2c | W8 | partly fixed | Seven of eight reason codes have a test. `PARSE_FAILED` has none, and the claim that it is unreachable holds. Missing: a tamper test from a process that outlives the fake call, a review section in `modules/workflows/README.md`, and the 30-day expiry |
| 2c | A1 | fixed | `ReviewFilePathTest`. Searches the PR's newest 100 succeeded jobs only |
| 2c | A2 | fixed | 40 s stop wait and five bootstrap attempts. `aFailedBootstrapIsRetriedAfterASlowExit`. Fake `launchctl` only |
| 2c | A3 | fixed | Ran `SKEPTIC_STREAM_IDLE` with `abc`, `nan`, `inf`, `0`: all refused cleanly. U+200B, U+FEFF, U+E0041 and U+202E are stripped. 503 is retried |
| 2c | A4 | fixed | `anUninstallWhoseUnloadFailsRemovesNothing`, `theSkepticDirectoryIsOwnerOnlyEvenWhenItExisted` |
| 2c | C1 | fixed | Schema bundled in `ai` and identical to the contract (`cmp`). `theBundledSchemaIsTheContract`, `theInstalledAppRegistersTheReviewHandlerAndRunsThePreflightFromItsOwnFiles`. It is a committed copy, not a build-time one |
| 2c | C2 | fixed | `JobOutcomeException`. `aBudgetExceededReviewResumesThroughTheApiToSuccess`, `aReviewThatNeedsAttentionExitsTwo`, `aBudgetExceededJobResumesAndItsLedgerRowHoldsTheTotalOfBothAttempts` |
| 2c | C3 | partly fixed | `PreflightService`, `POST /api/preflight`, `bin/skeptic preflight`, start-up run (`PreflightWiringTest`). The canary's `claude` is not stopped on shutdown (F6-2) |
| 2c | C4 | fixed | `SessionController`, `SessionEndpointTest` (3 tests) |

## New findings

### FIX-1 - git, process, cli

**F1-1 - medium - a backslash in a file name makes the whole PR undiffable**
- **Where:** `modules/git/src/main/java/dev/joao/skeptic/git/internal/diff/UnifiedDiffParser.java:113-114`, `modules/git/src/main/java/dev/joao/skeptic/git/internal/RealGitObjects.java:131`
- **Defect:** a path git allows but `RepoPath` refuses throws `IllegalArgumentException` out of `diff` and `files`.
- **Scenario:** a PR adds `a\b.txt` → the header decodes correctly, `RepoPath.of` throws → sync's `diff` and `facts` stages fail and every line mapping between those commits throws. This is 2a G1 with another character.
- **Fix:** pick one policy. Let `RepoPath` hold a backslash, or skip the file and report it on the `PrDiff`, as `grep` already does.
- **Confirmed:** by running, against a scratch repository through `RealDiffSource` and `RealGitObjects.files`.

**F1-2 - medium - a missing path with one space becomes an internal error**
- **Where:** `modules/git/src/main/java/dev/joao/skeptic/git/internal/CatFileBatch.java:105-116`
- **Defect:** the `missing` answer is parsed by counting spaces.
- **Scenario:** `blobSize(head, "no file.txt")` for an absent path → the header `<sha>:no file.txt missing` reads as type and size → `NumberFormatException`, two restarts, then `InfrastructureException`. The agent's `source` on such a path gets `internal_error`, not `not_found`. FIX-3 now calls `blobSize` before every read, so the reach grew in this wave.
- **Fix:** match `^[0-9a-f]{40} (\w+) (\d+)$` and treat everything else as absent. Add a one-space case to the contract.
- **Confirmed:** by running, for `blob` and `blobSize`.

**F1-3 - low - any non-zero `git grep` exit reads as "no matches"**
- **Where:** `RealGitObjects.java:243-247`
- **Scenario:** an unknown commit or corrupt object (exit 128) → empty list, the same as a clean miss.
- **Fix:** treat only exit 1 as empty and throw a typed error otherwise. See F3-1.
- **Confirmed:** by reading.

**F1-4 - low - gaps in the cap and the tree kill**
- **Where:** `modules/cli/src/main/java/dev/joao/skeptic/cli/internal/JdkProcessRunner.java:42`, `:179-198`, `:234-244`
- **Defect:** the cap does not cover `stdoutFile` or `start()`. Descendants get SIGKILL only if the root is still alive after the grace.
- **Scenario:** a root exits on SIGTERM while its child ignores it → the child keeps running.
- **Fix:** force-kill every surviving descendant after the grace, and stop calling the snapshot a "process group" in the Javadoc.
- **Confirmed:** by reading.

**F1-5 - low - a diff near the cap is held many times**
- **Where:** `modules/git/src/main/java/dev/joao/skeptic/git/internal/mapping/RealLineMapper.java:26-37`, `modules/core/src/main/java/dev/joao/skeptic/core/process/ProcessResult.java:18-19`
- **Scenario:** a 60 MiB diff → several hundred MB transiently in the JVM that serves the UI, and up to 8 parsed diffs cached with no byte bound.
- **Fix:** a lower cap for `git diff`, about 16 MiB, and a cache bounded by size.
- **Confirmed:** by reading.

### FIX-2 - sync, replay shim

**F2-1 - medium, suspicion - an unreachable previous SHA fails every sync of the PR**
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/sync/SyncHandler.java:105-112`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/internal/sync/SkillScriptRunner.java:103`
- **Defect:** the previous head goes into the one `git fetch`, and a `rebase_check.sh` exit of 2 is thrown.
- **Scenario:** the review file's `Reviewed at head` names a commit GitHub no longer serves, or a wrong SHA the agent wrote → sync fails on every retry and the PR cannot be re-reviewed.
- **Fix:** fetch the previous head separately and tolerate failure. Record exit 2 as "unreachable".
- **Confirmed:** by reading. The review-file route is latent until X1 is fixed.

**F2-2 - low - a stacked PR cannot be synced from the CLI**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/NewJobs.java:83-85`, `bin/skeptic`
- **Scenario:** `skeptic review N` on a PR based on `feature-parent` → `baseRef` defaults to `master`, the mismatch is found at the snapshot stage after all the recording, and the message says to sync with a `baseRef` no CLI flag can pass.
- **Fix:** add `--base`, or read `baseRefName` in the `refs` stage.
- **Confirmed:** by reading.

**F2-3 - low - `ci_log` presents an empty excerpt as real**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/read/handlers/CiLogHandler.java:48`, `contracts/mcp-tools.json:153`
- **Scenario:** the agent asks for a failing check's log → `excerpt: "", lines: 0`, which reads as "the log is empty". The brief's fallback was to say "not recorded".
- **Fix:** return an explicit note and correct the contract text.
- **Confirmed:** by reading.

**F2-4 - low - replay past the last duplicate is silent**
- **Where:** `modules/ai/src/main/resources/ai/replay/shim.sh:170`
- **Scenario:** a call repeated past its recorded duplicates gets the last answer for ever, and nothing shows it in the replay panel.
- **Fix:** append a line to a `replay-repeats` file.
- **Confirmed:** by reading.

### FIX-3 - mcp

**F3-1 - medium - patterns git rejects still read as "no matches"**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/read/EreCheck.java:15-54`
- **Defect:** the hand-written checker catches only unbalanced brackets and inverted intervals.
- **Scenario:** the agent greps `*foo` or `foo\` → `EreCheck` passes it, git exits 128, the port returns empty → `matches: []`. The agent concludes the symbol is unused.
- **Fix:** have `GitObjects.grep` report exits above 1 as a typed failure, map it to `invalid_pattern`, and drop the checker.
- **Confirmed:** the git behaviour by running (`git grep -E '*foo'` exits 128). The pass-through by reading.

**F3-2 - medium - a diff timeout becomes a permanent-sounding error and is retried in full each call**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/submit/ScopeFiles.java:45-49`, `DiffCache.java:43-69`
- **Defect:** `ScopeFiles` catches only `IllegalArgumentException`, and failures are not cached.
- **Scenario:** on a very large PR `RealDiffSource` throws `InfrastructureException` (30 s timeout, or FIX-1's new 64 MiB cap) → the agent is told "the same call will likely fail again" for every anchored finding, and each call re-runs the 30 s diff.
- **Fix:** map `InfrastructureException` to `unavailable` and cache the failure briefly.
- **Confirmed:** by reading. This is an interaction between FIX-1 and FIX-3.

**F3-3 - low - a lone oversized array item is dropped, not cut**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/read/OutputBudget.java:136-147`
- **Scenario:** one fact with a 400 KB payload → `facts: []` and "narrow the request". The agent can never see it.
- **Fix:** keep a stub with `id`, `title` and a marker.
- **Confirmed:** by running a harness against the built classes.

**F3-4 - low - the budget skips large top-level objects and error results**
- **Where:** `OutputBudget.java:57-68`, `ToolRegistryImpl.java:50`
- **Scenario:** an object outside an array kept 428,901 bytes in the harness. No current tool emits one. Error results echo agent input and are bounded only by the 1 MB request cap.
- **Fix:** fit errors too.
- **Confirmed:** by running, for the object case.

**F3-5 - low - the hint quota is in memory and counts attempts**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/submit/HintQuota.java:18-50`
- **Scenario:** a restart followed by a resume gives the job another 100 hints. Findings have no per-job cap at all.
- **Fix:** count in the sink, and cap findings.
- **Confirmed:** by reading.

**F3-6 - low - only ISO control characters are refused in paths**
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/submit/PathValidator.java:52-53`
- **Scenario:** U+2028, bidi overrides and zero-width characters pass and are echoed in messages. The path must exist in git, which limits the exposure.
- **Confirmed:** by reading.

### FIX-4 - ai

**F4-1 - medium - a process that leaves the group survives the run**
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/runner/ProcessGroups.java:16-18`, `RunExecution.java:539-561`
- **Defect:** the kill reaches only processes still in `claude`'s group, or seen as descendants at a 500 ms sample.
- **Scenario:** the agent's Bash runs `setsid` and then double-forks → the grandchild is in another group, reparented to launchd, and alive after the outcome. It keeps its sandbox, so it can still write to `work/`.
- **Suspicion:** if the real CLI starts each Bash command in its own session, even the plain `( nohup x & )` of 2b A2 survives against real `claude`. Only the fake proves the fix.
- **Fix:** record the group of every descendant seen and signal those too, then scan for processes whose working directory is under the run root. Add a `live` detached-process test.
- **Confirmed:** by running the exact wrapper string. After the group kill the plain double fork was dead and the `setsid` one was alive.

**F4-2 - medium, suspicion - `claude` no longer dies with a JVM that is killed**
- **Where:** `ProcessGroups.java:29`
- **Defect:** `setsid` takes `claude` out of the JVM's process group, so only `close()` stops it.
- **Scenario:** the JVM gets SIGKILL, crashes, or runs past launchd's exit timeout (see F5-3) → `claude` keeps spending up to its budget or `maxDuration`.
- **Fix:** have the wrapper fork a watchdog that holds a pipe from the JVM and kills the group on end of file.
- **Confirmed:** by reading only. Whether launchd reaps other sessions of the job was not tested.

**F4-3 - low - `maxDuration` now counts the time the Mac sleeps**
- **Where:** `RunExecution.java:540-545`
- **Scenario:** the Mac sleeps mid-review for longer than the time left → `TIMEOUT` on wake, with the spend lost.
- **Fix:** a monotonic time source for this one deadline, or document it.
- **Confirmed:** by reading.

**F4-4 - low - the per-run canary probe is still `#!/bin/sh`**
- **Where:** `modules/ai/src/main/resources/ai/replay/shim.sh:1`, `:28-29`
- **Defect:** FIX-4 fixed `canary.sh`, but the shim belongs to FIX-2 and still uses `/dev/tcp` under `sh`, with the "safe direction" comment.
- **Scenario:** `/bin/sh` changes with the CLI version unchanged → the old pre-flight pass stays valid and the per-run canary can never fire.
- **Fix:** `#!/bin/bash` in the shim, or add the resolved `sh` to the pre-flight key.
- **Confirmed:** by reading.

**F4-5 - low - the snapshot follows a swapped parent directory**
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/runner/ReviewSnapshots.java:53-57`
- **Scenario:** a survivor from F4-1 swaps `work/review` for a symlink between `isDirectory` and `Files.list` → regular files from elsewhere land in `control/review-snapshot`. The name pattern and head check still apply later.
- **Fix:** `SecureDirectoryStream`, or compare `toRealPath` with the expected path.
- **Confirmed:** by reading.

**F4-6 - low - a missing `claude` is reported as `NO_SYSTEM_INIT`**
- **Where:** `RunExecution.java:178-191`
- **Scenario:** perl starts, `exec` fails with exit 2 → `ABORTED/NO_SYSTEM_INIT`, not `LAUNCH_FAILED`.
- **Fix:** check the executable before launch.
- **Confirmed:** by running the wrapper against a missing path.

### FIX-5 - jobs, app, findings

**F5-1 - high - a live submission rewrites a finding that was already promoted**
- **Where:** `modules/findings/src/main/java/dev/joao/skeptic/findings/internal/SqliteFindings.java:101-117`
- **Defect:** `submitFinding` matches any existing row by (PR, file id) and at once updates its title, severity and `introduced`, and deletes and replaces its anchors and flow.
- **Scenario:** on a re-review the agent submits `B1` with a new title and severity. The job is then cancelled, or ends `needs-attention` or `PROMOTION_CONFLICT` → nothing is promoted, but the finding from the earlier promoted review is rewritten in the store the UI reads. The agent is untrusted, and this happens before any lint, head or byte check.
- **Fix:** write live submissions only to `finding_submission`, plus draft rows for new ids. Apply them to existing rows in the merger, after promotion.
- **Confirmed:** by reading. `aReReviewKeepsKeys...AcceptsSubmissionsOfEarlierFindings` asserts the behaviour. The FIX-6 conflict and cancel tests make no live submission, so they do not see it.

**F5-2 - medium - the sink runs `git diff` inside the write transaction on the only DB connection**
- **Where:** `SqliteFindings.java:83`, `:136`, with `maximum-pool-size: 1` in `application.yaml`
- **Defect:** FIX-3's diff cache sits in `mcp` and does not cover the sink's own `diffs.diff` and `git.blob`.
- **Scenario:** on a large PR every accepted `submit_finding` holds the connection for a full diff → API reads, SSE and `cancel` wait behind it, and Hikari's 30 s timeout turns that into 500s.
- **Fix:** read git before `tx.execute` and give the sink a cached `DiffSource`.
- **Confirmed:** by reading. The timing is a suspicion.

**F5-3 - medium, suspicion - shutdown can outlast launchd's kill timeout before `claude` is stopped**
- **Where:** `modules/jobs/src/main/java/dev/joao/skeptic/jobs/internal/JobQueueImpl.java:373-380`, `modules/app/src/main/java/dev/joao/skeptic/app/wiring/JobsWiring.java:105-106`, `ops/dev.joao.skeptic.plist`
- **Defect:** `queue.close()` can take up to 30 s, and the process owners close only after it. The plist sets no `ExitTimeOut`, so launchd kills at 20 s.
- **Scenario:** a review handler is in lint or git, not in the cancellable wait, when the app stops → SIGKILL arrives before `ClaudeRunner.close()`, and F4-2 applies.
- **Fix:** close the process owners first or in parallel, and set `ExitTimeOut` to about 45.
- **Confirmed:** by reading.

**F5-4 - low - an `Error` from a handler stops the AI worker for good**
- **Where:** `JobQueueImpl.java:451`, `:550`
- **Scenario:** a `StackOverflowError` or `NoClassDefFoundError` → the job stays `RUNNING`, the poll loop ends, and no AI job runs until a restart. Probably older than this wave.
- **Fix:** catch `Throwable`, end the job `FAILED`, keep the loop alive.
- **Confirmed:** by reading.

**F5-5 - low - `skeptic.cost-cap` is validated and then ignored**
- **Where:** `modules/app/src/main/resources/application.yaml:26`, `modules/jobs/src/main/java/dev/joao/skeptic/jobs/internal/CostLedgerImpl.java:16`
- **Scenario:** the shipped value is 10.00, the ledger uses a built-in 30 → a PR can spend three times what the config says. The tracker lists it. It matters for the exit check's real spend.
- **Fix:** pass the property to `JobsModule.costLedger`.
- **Confirmed:** by reading (`JobsWiring.java:41-43`).

**F5-6 - low - small queue and transport items**
- `modules/app/src/main/java/dev/joao/skeptic/app/mcp/ToolCallRunner.java:36`: a job's semaphore is never removed.
- `JobQueueImpl.java:177`: after a cancel, a new identical request gets 200 with the `CANCELLED` job, so `bin/skeptic review --wait` reports "cancelled" for a fresh request.
- `JobQueueImpl.java:400-408`: `recover()` turns `INTERRUPTED` AI jobs into `ABORTED` on any start where the handler is not registered, for example with `claude` missing from `PATH`.
- **Confirmed:** by reading.

### FIX-6 - review handler, wiring, CLI, install

**F6-1 - medium - an interrupted review cannot be resumed from the app**
- **Where:** `JobQueueImpl.java:314`, against `ReviewHandler.java:238` and `contracts/openapi.yaml:467`
- **Defect:** the queue resumes only `BUDGET_EXCEEDED`. The contract and the controller Javadoc say "interrupted or budget-exceeded".
- **Scenario:** a reinstall two hours into a review → cost and session are stored, the job is `INTERRUPTED`, and `POST /api/jobs/{id}/resume` answers 409. The tests call `handler.review` directly.
- **Fix:** accept `INTERRUPTED` AI jobs in `resume`, with an API test.
- **Confirmed:** by reading. The tracker lists it as a follow-up.

**F6-2 - medium - the pre-flight `claude` outlives the app and has a three-hour limit**
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/canary/PreflightCanary.java:75`, `modules/app/src/main/java/dev/joao/skeptic/app/api/preflight/PreflightService.java:134`, `modules/app/src/main/java/dev/joao/skeptic/app/wiring/PreflightWiring.java:72`
- **Defect:** each canary builds a private `ClaudeRunner` that no `ProcessOwner` closes, with the review's `RunnerOptions`.
- **Scenario:** the app stops during the start-up canary → its `claude` runs on in its own session. `bin/skeptic preflight` gives up after 900 s while the server-side run continues and answers 409 to retries.
- **Fix:** one canary runner bean registered as a `ProcessOwner`, with a `maxDuration` of a few minutes.
- **Confirmed:** by reading.

**F6-3 - low - a paid canary on every start while the last result is a failure**
- **Where:** `PreflightWiring.java:67-72`, `PreflightService.java:115`
- **Scenario:** the sandbox is broken and the plist has `KeepAlive` → every login or restart spends up to 0.50 USD, and `preflight-<ulid>` run directories are never removed.
- **Fix:** at start-up run only when no record exists for the key, and delete the directory afterwards.
- **Confirmed:** by reading.

**F6-4 - low - a merge failure after promotion leaves file and store apart**
- **Where:** `ReviewHandler.java:625-633`
- **Scenario:** SQLite is busy at merge → the file is promoted, the job ends `FAILED: INTERNAL_ERROR`, `reviewFilePath` hides the path, and that job's submissions are never merged. A cancel after the check at `:610` leaves a `CANCELLED` job with a promoted file.
- **Fix:** a `MERGE_FAILED` needs-attention outcome that names the path, and a re-merge on the next start.
- **Confirmed:** by reading.

**F6-5 - low - leftovers of the removed `preflight-api` switch**
- **Where:** `bin/skeptic:641-644`, `ReviewWiring.java:90-97`, `ops/dev.joao.skeptic.plist:21`
- **Scenario:** on a 404 the CLI tells the user to pass `--skeptic.review.preflight-api=true`, which `d82f74b` made inert.
- **Fix:** say the app is too old, and drop the property and the plist line.
- **Confirmed:** by reading.

**F6-6 - low - unknown review params are ignored silently**
- **Where:** `modules/workflows/src/main/java/dev/joao/skeptic/workflows/review/ReviewParams.java:39-55`
- **Scenario:** `{"efort":"low"}` runs at `high` with no warning.
- **Fix:** refuse unknown keys with `INVALID_PARAMS`.
- **Confirmed:** by reading.

**F6-7 - low - FIX-6 edited a file outside its `owns` list**
- **Where:** `modules/app/src/test/resources/application-test.yaml` in `0e58c4f`
- **Scenario:** FIX-5 owns `modules/app/src/test/**`, FIX-6 does not. The other five commits are clean.
- **Confirmed:** by running the `bin/check-ownership` matching logic over each commit's file list.

### Cross-cutting

**X1 - high - the app never records `rebase_check.sh`, so 2a W2 is still broken for every re-review**
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/wiring/WorkflowsWiring.java:69-78`, `modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/NewJobs.java:31`, `:76-79`
- **Defect:** the wiring uses the `SyncSettings` constructor without `reviewsDir`, and the API refuses `oldBase` and `oldHead` as unknown SYNC params. `bin/skeptic` sends neither.
- **Scenario:** a re-review of PR N from the installed app → `previousReview` is empty, nothing is recorded → the agent's `rebase_check.sh` calls `gh pr view N --json baseRefName`, the shim misses, and the script dies with "Could not read the base branch".
- **Fix:** pass the directory `ReviewWiring.java:299` already resolves into `SyncSettings`, and add an app-level re-review test that replays with no misses.
- **Confirmed:** by reading both sides. The tracker lists the wiring as an open request, but not that it leaves W2 open.

**X2 - medium - no test crosses the sync, git and mcp seam (2a X1 still open)**
- **Where:** no file. `modules/mcp` tests use `InMemoryGit` and a synthetic `PrContextFixture`.
- **Scenario:** F1-1, F1-2 and F3-1 all sit at that seam and none is seen by a module test. A PR with a backslash path, a path with a space and a failing check would show all three.
- **Fix:** one integration test in `workflows` or `app` that syncs such a fixture PR and calls every read tool over real git against the output schemas.
- **Confirmed:** by a grep of the tests.

**X3 - low - contract text drifts from the filters**
- **Where:** `contracts/openapi.yaml:11-12`, `:43`
- **Defect:** the contract says `Host` and `Origin` must be `127.0.0.1:7779` and that tokens expire after 24 hours of inactivity. The filter accepts `localhost`, `::1` and any port, and the token lives as long as the process.
- **Fix:** align the text, or check the port in `isLoopbackOrigin`.
- **Confirmed:** by reading.

## Security core

- **Sync never runs scripts next to PR content - holds.**
  - Every script runs in `runs/<sync job>/repo`, a `--shared --no-checkout` clone that holds only `.git`.
  - `requireNoWorkingTree` runs after the clone is made and before each script.
  - The real `pr_context.sh` and `rebase_check.sh` only `cd` to the repository top level and run no `checkout`, `worktree`, `archive` or `show`.
  - The environment is an allow list with no `GIT_*`, `PYTHON*` or `BASH_ENV`, and `PATH` is the recorder directory plus fixed system directories.
  - `GIT_ALLOW_PROTOCOL=file` blocks a script's own fetch. Ran it: "transport 'https' not allowed".
  - The real skill has `python3 -I` at `pr_context.sh:336`.
  - SHAs are typed and branch names are checked before they reach a refspec.

- **The review run cannot reach real CLIs - holds, checked lightly.**
  - The sync recorders live in `<run>/sync/bin` and are deleted in a `finally`.
  - The review copies only replay data, refusing symlinks, and the runner installs the shims into `control/bin`.
  - The settings template keeps `allowedDomains: []`.
  - I did not re-audit the sandbox settings, which this wave did not change.
  - Residual: F4-4.

- **Only the checked snapshot bytes are promoted - holds for the file, not for the findings store.**
  - `pick` reads the snapshot once and checks the runner's SHA.
  - Those in-memory bytes are parsed, head-checked, linted from a 0700 temporary copy that is re-hashed, and promoted. There is no re-read by path.
  - The store is the gap: live submissions change promoted findings before any check (F5-1).

- **Tokens are scoped and revoked - holds.**
  - The job token is closed on every path, including interrupt.
  - The repair gets a new token, the old one is revoked, and `mcp.json` is rewritten 0600.
  - Scope, MCP slots and submissions come only from the validated token.
  - The issuer is in memory, so nothing survives a restart.

- **Processes die with the run and with the app - partly.**
  - Every ending signals `claude`'s group with TERM and then KILL, and `close()` does the same on a graceful stop.
  - Gaps: a process that leaves the group (F4-1, confirmed), a JVM that dies without `close()` (F4-2, F5-3), and the pre-flight's runner (F6-2).

- **Browsers cannot reach `/api` or `/mcp` by any path encoding - holds.**
  - `LoopbackOnlyFilter` makes no path test: peer address, `Host`, `Origin` and `Sec-Fetch-Site` are checked on every request.
  - `SessionTokenFilter` exempts exactly `/mcp` and `POST /api/session` on the decoded path with semicolon content removed.
  - `/api/session;x`, `//api/session` and `/%61pi/session` reach only the session controller, which the loopback filter still guards. `/api/session/`, `/API/session` and `/mcp/../api/...` are not exempt.
  - `POST /api/session` gives the token to any local process. That is no new exposure, since `index.html` already carries it.
  - A cross-site page is refused on `Origin` or `Sec-Fetch-Site`, a rebinding page on `Host`, and there is no CORS mapping.
  - `POST /api/preflight` needs the session token.
  - Residual: the `Origin` port is not checked (X3).

## Test counts observed

From `modules/<m>/build/test-results/*/*.xml`. `CI=true ./gradlew check --continue` was green but fully up to date, so I re-ran the nine touched modules with `cleanTest test` (build successful, 3 min 49 s) and `:workflows:skillTest`.

| Module | Suites | Tests | Failures | Errors | Skipped | Run |
|---|---|---|---|---|---|---|
| core | 9 | 133 | 0 | 0 | 1 | re-run |
| cli | 8 | 103 | 0 | 0 | 0 | re-run |
| git | 11 | 121 | 0 | 0 | 0 | re-run |
| ai | 24 | 236 | 0 | 0 | 0 | re-run |
| mcp | 29 | 287 | 0 | 0 | 0 | re-run |
| jobs | 7 | 89 | 0 | 0 | 0 | re-run |
| findings | 5 | 61 | 0 | 0 | 0 | re-run |
| workflows | 16 | 137 | 0 | 0 | 0 | re-run |
| app | 41 | 332 | 0 | 0 | 0 | re-run |
| workflows (`skillTest`) | 1 | 2 | 0 | 0 | 0 | re-run |
| analyse | 8 | 54 | 0 | 0 | 0 | up to date |
| reviewfile | 5 | 51 | 0 | 0 | 0 | up to date |
| store | 2 | 26 | 0 | 0 | 0 | up to date |
| graph, index, overlay | 1 each | 22 each | 0 | 0 | 0 | up to date |

The one skip is `ScriptedProcessRunnerContract.openStdinAllowsRequestAndResponse`, an assumption on the fake. The counts match the tracker (core is 133 against the tracker's 132). No flaky failure appeared in one re-run.

## Not checked

- **`bin/check` in full:** only the Gradle half ran. The boot jar, frontend lint, prettier, Playwright and the OpenAPI lint were not run. `node contracts/validate-mcp-schemas.js` passed.
- **Live behaviour:** no `claude`, `gh` or network. Unverified: whether the real CLI puts Bash children in their own session (F4-1), whether the exact tool-set assertion holds on a CLI newer than 2.1.322, and the real replay of a re-review.
- **A real install:** nothing was installed. launchd's kill timing and whether it reaps other sessions (F4-2, F5-3) are argued from the code. The install tests use a fake `launchctl`.
- **Races:** 2b C1 and J1 and the `close()` paths were judged from their tests and the code, not stressed.
- **`ai` skill test:** its XML is from an earlier day and was not re-run.
- **Sandbox settings and the `rundir` template:** read only where this wave touched them.
- **Mutation claims in the tracker:** not reproduced.
- **Memory at the 64 MiB cap, non-UTF-8 file names, submodule entries:** not run.

## Verdict

M1's code is ready to attempt the exit check, with conditions, and not ready to be called done.

- **Ready:** the four items that blocked the installed app in wave 2c (C1 to C4) are fixed with tests from the installed layout. The sync blocker is closed. Job outcomes, the ledger, the session endpoint and the pre-flight work end to end under test. A first review of a master-based PR should run from a real install.
- **Before the exit check:**
  - Wire `skeptic.cost-cap` (F5-5), or accept that the cap is 30 USD and not the configured 10.
  - Set `ExitTimeOut` and close the process owners first (F5-3).
  - Watch for stray processes after each run (F4-1). The three real reviews are the first chance to see how the real CLI groups its children.
- **Before any re-review counts towards the exit:** X1 and F5-1. Without them a re-review loses its `rebase_check.sh` answer, and the agent can rewrite promoted findings from a run that promotes nothing.
- **Soon after:** F1-1 and F1-2 (one PR file name can still break sync or a read tool), F3-1, F6-1, F6-2 and the seam test in X2.
