# core

Domain types, ports, ULIDs and errors. Test fixtures hold the fakes and contract suites for every port.

- **May depend on:** JDK and JSpecify only.
- **Test:** `CI=true ./gradlew :core:check`

## Public API

| Package | Content |
|---|---|
| `core` | `InfrastructureException` |
| `core.model` | `CommitSha`, `PrNumber`, `RepoPath`, `LineRange`, `Side`, `SymbolId`, `Severity`, `FindingFileId`, `FindingKey`, `Anchor`, `AnchorRole`, `Introduced`, `Disposition` |
| `core.id` | `Ulid`, `UlidGenerator` (monotonic, injected `Clock`) |
| `core.process` | `ProcessRunner`, `ProcessSpec`, `ProcessResult`, `RunningProcess` |
| `core.git` | `GitObjects`, `DiffSource`, `LineMapper`, `PrDiff`, `FileDiff`, `Hunk`, `DiffLine` |
| `core.code` | `CodeFacts` (provisional until S1), `CodeIntel`, facts and call graph types |
| `core.overlay` | `OverlayQuery`, `ProposalSink`, `OverlayNote`, `OverlayProposal` |
| `core.finding` | `SubmissionSink`, `FindingQuery`, `ReviewScope`, submissions, `FindingView` |
| `core.plan` | `PlanSource`, `Plan`, `ReviewUnit`, `Signal` |
| `core.pr` | `PrSnapshots`, `PrSnapshot` |
| `core.job` | `JobEvents`, `JobId`, `JobType`, `JobStatus`, `JobEvent` |

## Test fixtures (`testFixtures(project(":core"))`)

Package `dev.joao.skeptic.core.testing`. Each fake passes the same contract suite the real implementation must extend (`FakesHonourContractsTest`).

| Port | Fake | Contract suite | Real implementation |
|---|---|---|---|
| `ProcessRunner` | `ScriptedProcessRunner` | `ProcessRunnerContract` | cli |
| `GitObjects`, `DiffSource`, `LineMapper` | `InMemoryGit` (from a `RepoSpec`) | `GitContract` | git |
| `CodeFacts` | `InMemoryCodeFacts` | `CodeFactsContract` (Java sources plus expected facts) | index |
| `CodeIntel` | `StubCodeIntel` (canned) | `CodeIntelContract` (graph over `InMemoryCodeFacts`) | graph |
| `SubmissionSink`, `FindingQuery` | `InMemoryFindings` | `SubmissionSinkContract` | findings |
| `PrSnapshots` | `InMemoryPrSnapshots` | `PrSnapshotsContract` | workflows |
| `OverlayQuery`, `ProposalSink` | `InMemoryOverlay`, `InMemoryProposals` | written by OVL-1 against `fixtures/overlay` | overlay |
| `PlanSource` | `StubPlanSource` | none | analyse |
| `JobEvents` | `RecordingJobEvents` | none | jobs |

Also `MutableClock`.

`CodeIntelContract` has no implementation in `core`, so GRF-1 is the first to run it. `GitContract` expectations were checked against real git 2.x output. `Hunk.header()` is the numeric part only: git appends a section heading after the second `@@`.

## Decisions for G0 review

- Lambda ids: `Type#method(params)$lambda1`. Constructors: `Type#Type(params)`, including implicit ones. Both wait on S1.
- `CodeFacts.referencesFrom` excludes references inside nested lambdas and classes. Those belong to the lambda symbol.
- BASE anchors refer to the merge-base, not the base branch tip.
- `Disposition` follows the skill's five labels (Open, Fixed, Not relevant, Voided, Regressed).
