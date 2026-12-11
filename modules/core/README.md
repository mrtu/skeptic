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
| `core.git` | `GitObjects`, `DiffSource`, `LineMapper`, `PrDiff`, `FileDiff`, `Hunk`, `DiffLine`, `GrepMatch`, `LogEntry`, `BlameLine` |
| `core.code` | `CodeFacts` (provisional until S1), `CodeIntel`, facts and call graph types, `NamePosition` |
| `core.overlay` | `OverlayQuery`, `ProposalSink`, `OverlayNote`, `OverlayProposal` |
| `core.finding` | `SubmissionSink`, `FindingQuery`, `ReviewScope`, submissions, `FindingView`. For an agent's turn on a finding (THR §2.3): `AskSink` (`reply`, `propose`, `seal`), `AskScope` (one PR, the pinned commits, one finding, the user message answered), `ProposalSubmission` (one record per `propose_*` tool), `ProposalKind`, `AskResult`, `SealedAsk` |
| `core.plan` | `PlanSource`, `Plan`, `ReviewUnit`, `Signal` |
| `core.pr` | `PrSnapshots`, `PrSnapshot`, `PrContext`, `CiCheck`, `ReviewThread`, `ThreadComment` |
| `core.facts` | `Fact`, `FactKind`, `FactSource`, `FactsPack`, `FactProvider`, `FactContext`, `FactsStore` |
| `core.job` | `JobEvents`, `JobId`, `JobType`, `JobStatus`, `JobEvent` |
| `core.review` | `RebaseVerdicts`, `RebaseRecord`, `RebaseResult` (the `rebase_check.sh` verdict per PR head, UX §3.1) |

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
| `FactsStore` | `InMemoryFactsStore` | `FactsStoreContract` | analyse |
| `RebaseVerdicts` | `InMemoryRebaseVerdicts` | `RebaseVerdictsContract` | workflows (UX-1) |
| `AskSink` | `InMemoryAskSink` (every finding open unless marked `closed`) | `AskSinkContract` (the implementation supplies a scope on an open `WARNING` finding and one on a closed finding) | findings (THR-2) |
| `OverlayQuery`, `ProposalSink` | `InMemoryOverlay`, `InMemoryProposals` | written by OVL-1 against `fixtures/overlay` | overlay |
| `PlanSource` | `StubPlanSource` | none | analyse |
| `JobEvents` | `RecordingJobEvents` | none | jobs |

Also `MutableClock`.

`CodeIntelContract` has no implementation in `core`, so GRF-1 is the first to run it. `GitContract` expectations were checked against real git 2.x output. `Hunk.header()` is the numeric part only: git appends a section heading after the second `@@`.

## Decisions for G0 review

- Lambda ids: `Type#method(params)$lambda1`. Constructors: `Type#Type(params)`, including implicit ones. Both wait on S1.
- `CodeFacts.referencesFrom` excludes references inside nested lambdas and classes. Those belong to the lambda symbol.
- Lambda edge: `ReferenceKind.CONTAINS_LAMBDA` from enclosing method to lambda symbol, positioned at `->` or start. Pinned in both `CodeFactsContract` and `CodeIntelContract`.
- Anonymous class edge: `ReferenceKind.CONTAINS_CLASS` from enclosing method to anonymous class symbol, positioned at `new` keyword.
- BASE anchors refer to the merge-base, not the base branch tip.
- `Disposition` follows the skill's five labels (Open, Fixed, Not relevant, Voided, Regressed).
- `GitObjects.resolve` rejects `-`-prefixed input to prevent option injection.
- `PrSnapshot` has typed `PrContext` only (no legacy `contextJson`).
- `ProcessSpec.stdin` bytes are written and the stream closed before `start()` returns. The `stdin()` stream on `RunningProcess` can be used for persistent processes.
- `FileDiff` mode fields are `Optional<String>` octal (100644, 100755, 120000, 160000), validated in constructor.
- `ProposalSink.propose` takes the `ReviewScope` for base-text and per-job checks (DESIGN §10).
- Reference positions include end line and column for precise go-to-definition from use sites.
- Symbol name position allows navigation to the declaration's name, not just its start.
- `symbols()` and `references()` streams must be closed by callers (try-with-resources).
- `InMemoryFindings` compares quoted text exactly (no `strip()`), and `quotedSha256` hashes the text read at the anchor.
- `pendingDecisions`: OPEN findings from latest review whose disposition the user hasn't decided yet (no human disposition recorded).
- Facts pack tiers grow with phases: tier 1 (phase 1), tier 2 (phase 2), tier 3 (phase 3), tier 4 (phase 4), plus opt-in Bazel results.
- Unresolved call targets use `?#methodName(argCount)` as the symbol id, with `Confidence.NAME`.
- Deleted files have no hunks in their `FileDiff` (empty list), as there is nothing to show in the diff view.
- `ProcessSpec.inheritEnvironment` false means the process sees only the explicitly provided environment variables, not the parent process's environment.
- THR contract (2026-12-11): `core.finding.ProposalKind` (an agent's proposal on a finding) is a different type from `core.overlay.ProposalKind` (overlay write-backs). Anchors in a `ProposalSubmission` are checked against git by the MCP tool, as for `submit_finding`, so `AskSink` checks only their role and count. `seal` is idempotent, so a handler that stops after sealing can seal again.
