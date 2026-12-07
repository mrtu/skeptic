# Wave 2b review - AI-4, MCP-2, APP-2, APP-5 and coordinator commits

Scope: `21f3a24^..c73d4cd`. I read the main code of all four work packages end to end, plus the test classes that carry the acceptance items. "Confirmed by running" means I ran it; "confirmed by reading" means I traced the code path but did not run it; "suspicion" means I could not prove it.

No blocker found. One high finding (AI-4, start-up assertions fail open) and seven medium ones.

## AI-4 - runner, canary, pre-flight gate

The argv and env goldens are hand-written from §7.3 and match it, not copied from output. Fixed env variables win over `extraEnvironment`, and nothing is inherited. Model, effort and session id are token-checked, and a prompt starting with `-` is refused. I found no way for PR content or the agent to widen permissions through argv or env.

### A1. high - a stream without `system/init` passes every start-up assertion
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/runner/RunExecution.java:457-462` and `:615-632`.
- **Defect:** the assertions run only inside `onInit`, and with no init the supervisor completes `expansionDone` and `fromResult` returns `SUCCEEDED`.
- **Scenario:** `claude` emits a `result` success line but no parseable `system/init` (for example a CLI release renames or reshapes the event). The run then ends `SUCCEEDED` with an empty `assertionFailures`, although MCP connection, skill, model, permission mode and the skill expansion were never checked.
- **Fix:** in `complete`, when no init was seen (or the expansion was requested and never verified), set `ABORTED` with a code such as `NO_SYSTEM_INIT`. Add a test.
- **Confirmed by running:** a throwaway test with `ScriptedProcessRunner` returning only a `result` line and `RunnerFixtures.reviewExpectations()` printed `status=SUCCEEDED code=Optional.empty failures=[]`.

### A2. medium - a detached process outlives the run
- **Where:** `RunExecution.java:487-509`.
- **Defect:** descendants are sampled every 500 ms, so a process that double-forks between samples is never recorded and `killSeen` misses it.
- **Scenario:** the agent's Bash runs `( nohup sleep 9999 >/dev/null 2>&1 & )`. The subshell exits at once, the child is reparented to launchd, and it is still alive after the outcome is returned. It keeps its sandbox, so it can still write to `work/` and `repo/`.
- **Fix:** start `claude` in its own process group or session and signal the group (DESIGN §5.5 says "SIGTERM to the process group"). Otherwise, at the end, scan for processes whose cwd or arguments are under the run root.
- **Confirmed by running:** a fake `claude` script that detaches `/bin/sleep 60` and then prints a result gave `status=SUCCEEDED aliveAfterRun=true`.

### A3. medium - the canary has no positive control, so a shell without `/dev/tcp` passes silently
- **Where:** `modules/ai/src/main/resources/ai/canary/canary.sh:26`, `modules/ai/src/main/resources/ai/replay/shim.sh:29-32`, `modules/ai/src/main/java/dev/joao/skeptic/ai/internal/canary/CanaryProbe.java:83-86`.
- **Defect:** the probe is the bash-only `/dev/tcp` under `#!/bin/sh`, and the pre-flight `network` check passes whenever there are zero hits.
- **Scenario:** `/private/var/select/sh` points at dash or zsh, or a future macOS changes `/bin/sh`. The connection is then never attempted, the pre-flight records a pass with the sandbox off, and the per-run canary can never fire. The shim comment calls this "the safe direction", but it is the unsafe one.
- **Fix:** before trusting an absent hit, have Skeptic run the same probe line itself, unsandboxed, through `ProcessRunner` against the listener, and fail the pre-flight (and refuse runs) if no hit arrives. Or use `#!/bin/bash` and check for it.
- **Confirmed by running:** against a local `nc -l`, `/bin/sh` (bash on this machine) printed `OPEN` and `/bin/dash` printed blocked without connecting.

### A4. low - the review snapshot can follow a symlink swapped in after the check
- **Where:** `RunExecution.java:591-597`.
- **Defect:** `isRegularFile(NOFOLLOW_LINKS)` is followed by `Files.size` and `Files.readAllBytes`, which both follow links.
- **Scenario:** a survivor from A2 flips `work/review/x_review.md` between a file and a link to `~/.ssh/id_ed25519` or `control/mcp.json`. When it wins the race, those bytes land in `control/review-snapshot/` and go on to reconcile.
- **Fix:** open with `Files.newByteChannel(file, Set.of(READ, NOFOLLOW_LINKS))` and take size and bytes from the channel.
- **Confirmed by reading.**

### A5. low - a canary connection before the process handle is stored aborts the outcome but never kills `claude`
- **Where:** `RunExecution.java:140`, `:175`, `:391-407`.
- **Defect:** `abort` records the decision, finds `process == null` and skips the terminate. Nothing re-checks after `process = started`.
- **Scenario:** any local connection (a port scan, a browser page probing loopback) reaches the port in the spawn window. The run is `ABORTED` on paper but `claude` runs to completion and spends its budget.
- **Related:** any local TCP connect at any time aborts a run, which is a cheap denial of service that fails closed.
- **Fix:** after assigning `process`, re-check `decision` and terminate.
- **Confirmed by reading.**

### A6. low - oversized or odd review files are skipped silently
- **Where:** `RunExecution.java:591-594`.
- **Defect:** a review file over 4 MB, or a non-regular entry, is left out of the snapshot with no warning or outcome field.
- **Scenario:** WF-2 sees "no review file" instead of "review file too large".
- **Fix:** record skipped names in the outcome.
- **Confirmed by reading.**

### A7. low - stale documentation and a dead option
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/runner/RunnerOptions.java:10-18`, `modules/ai/src/main/java/dev/joao/skeptic/ai/runner/ClaudeRunner.java:14`, `docs/wp/AI-4.md`.
- **Defect:** `canarySettle` is never read. The `ClaudeRunner` Javadoc says the run is killed "during or after a Bash call". The brief's acceptance says a connection before any tool call is not fatal.
- **Actual behaviour:** the code and the amended DESIGN §7.4 make every connection fatal, and `canaryBeforeAnyToolCallIsFatalToo` tests that. The behaviour is right and the texts are stale.
- **Fix:** remove the option, and update the Javadoc and brief.

### A8. low - timing-dependent tests
- **Where:** `modules/ai/src/test/java/dev/joao/skeptic/ai/runner/ClaudeRunnerScenariosTest.java:290`, `:346`, `:361`.
- **Defect:** the tests assert wall-clock bounds (`< 5 s`, `< 2900 ms`, `> 2900 ms`).
- **Scenario:** a loaded machine, such as several agents running Gradle, makes a correct run fail.
- **Fix:** assert on what happened (no `result` in the trace, exit 143 or 137) and drop the elapsed bounds.
- **Not observed failing.**

### A9. low, suspicion - the gate key covers less than what the pre-flight tests
- **Where:** `modules/ai/src/main/java/dev/joao/skeptic/ai/canary/CliIdentity.java:44`.
- **Defect:** a pass is keyed by CLI version and the bundled settings template hash only.
- **Scenario:** a change to `Invocations` (for example a wider `--allowedTools`) or to `canary.sh` leaves an old pass valid.
- **Related:** `PreflightCanary.run` accepts any `RunDirectory`, so the settings actually tested are not tied to the hash that is recorded.
- **Fix:** hash the template, the argv skeleton and the canary script together.

## MCP-2 - submission and proposal tools

Handlers reach only the two sinks, `GitObjects.blob` and `DiffSource.diff`. Echoed untrusted text goes through `Args.quote`, which is cut and JSON-escaped. Paths go through `PathValidator` and `RepoPath`, and git sees them only as `<sha>:<path>` on `cat-file --batch` stdin, with newlines refused, so I found no option or path injection. The 95 tests cover each rule with its fix-it message, and schema conformance is checked against the contract.

### M1. medium - every anchored submission re-runs the whole PR diff
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/submit/ScopeFiles.java:44` with `modules/git/src/main/java/dev/joao/skeptic/git/internal/diff/RealDiffSource.java:31-37`.
- **Defect:** `ScopeFiles` is built per call and `RealDiffSource` has no cache, so each `submit_finding` with a BASE anchor or an introduced primary runs `merge-base` and a full `git diff`.
- **Scenario:** a large netspring PR with 30 findings pays 30 full diffs. A slow one hits APP-5's 30 s timeout: the agent is told `timeout` while the handler may still store the finding (see P1).
- **Fix:** cache the `PrDiff` per (base, head) in the registry or the wiring, or read the merge-base from the snapshot.
- **Confirmed by reading. The real-world timing is a suspicion.**

### M2. low - any `IllegalArgumentException` becomes "the PR diff is not available. Try again later"
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/submit/SubmitFindingHandler.java:46`, `SubmitHintHandler.java:52`, `OverlayProposalHandler.java` (same catch).
- **Scenario:** an anchor path containing `\n` passes `PathValidator` and `RepoPath`. `CatFileBatch.blob` (`CatFileBatch.java:40`) then throws, and the agent gets a retry-later message for an input it should fix.
- **Related:** the tests use `InMemoryGit`, which does not throw here. The same path is printed unquoted in other messages (`AnchorChecker.java:86`).
- **Fix:** reject control characters in paths with a fix-it message, catch only around `files.diff()`, and quote paths in messages.
- **Confirmed by reading.**

### M3. low - "flow nodes resolve" is only half delivered, and undocumented
- **Where:** `modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/submit/AnchorChecker.java:164-196`, `OverlayProposalHandler.java:123`.
- **Defect:** a flow step with only a `symbol` is accepted if the id is well-formed, and nothing resolves it. `overlay_learn` files are not checked for existence, although §8.2 says "validated now".
- **Scenario:** `flow: [{symbol: "does.not.Exist#x()", note: "..."}]` is stored as an accepted flow.
- **Fix:** document the limitation in the README until a symbol port exists, and check `overlay_learn` files with `ScopeFiles`.
- **Confirmed by reading.**

### M4. low - several stored strings have no length limit
- **Where:** `contracts/mcp-tools.json` (coordinator's file).
- **Defect:** these have no `maxLength`: `anchors[].path`, `anchors[].quoted`, `flow[].symbol`, hint `unit`, overlay `module`, `question`, `overlay_flag.note`, and overlay step `file` and `symbol`.
- **Scenario:** a `submit_hint` with a 900 KB `unit` is stored, and the number of hints per job is not limited either. Only APP-5's 1 MB request cap bounds it.
- **Fix:** contract change request for limits, plus a per-job cap on hints in the sink.
- **Confirmed by reading the contract.**

## APP-2 - jobs and PR API, SSE, wiring, SQLite `FactsStore`

Problem responses, path and param validation (`baseRef` regex, no leading `-`, no `..`), the SQLite `FactsStore` and the wiring read correctly. The contract test validates real responses, and the coverage test lists implemented against pending operations.

### J1. medium, suspicion - the stream can end without the job's last event
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/JobEventsController.java:50`, `:140-148`, with `modules/jobs/src/main/java/dev/joao/skeptic/jobs/internal/JobQueueImpl.java:527-535`.
- **Defect:** the queue writes the terminal status and then emits the terminal event as two separate statements. The relay waits a fixed 200 ms after seeing a terminal status before it sends `end`.
- **Scenario:** the pool has one JDBC connection (`maximum-pool-size: 1`). If the `job_event` insert waits more than 200 ms behind another query, the client gets `end` without `succeeded` or `failed` and stops listening.
- **Related:** a pump triggered by an earlier event after `ending` is set skips the grace entirely. `eventsArriveInOrderAndTheStreamEndsWhenTheJobSucceeds` asserts the exact sequence, so the same timing would make it flaky.
- **Fix:** write the status and terminal event in one transaction, or end the stream only after an event of a terminal type has been sent.
- **Not reproduced.**

### J2. low - four threads serve every stream, with blocking sends
- **Where:** `JobEventsController.java:54-55`, `:123`.
- **Defect:** `pump` writes to the socket while holding one of four pool threads.
- **Scenario:** four clients that stop reading stall all job streams until the 30 minute emitter timeout.
- **Related:** a silently dropped client keeps its subscription until the next send or that timeout. That is bounded, so it is not a leak.
- **Fix:** an unbounded virtual-thread executor, or a per-relay serial executor.
- **Confirmed by reading.**

### J3. low - 200 versus 202 on enqueue is decided by a racy before-and-after read
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/JobsController.java:103-105`.
- **Scenario:** two identical POSTs arrive together. Both read `before` without the job, so the second, which is a duplicate, also answers 202.
- **Fix:** have `JobQueue.enqueue` report whether the job was created.
- **Confirmed by reading.**

### J4. low - whole-table reads on hot paths
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/api/prs/PrsController.java:87`, `JobsController.java:113`, `modules/workflows/src/main/java/dev/joao/skeptic/workflows/internal/facts/SqliteFactsStore.java` (`latest`).
- **Defect:**
  - `/api/prs` runs one `latest` and one job list per PR.
  - Job detail loads every event to return the last 50.
  - `FactsStore.latest` deserialises every pack of the PR.
- **Scenario:** an AI job with thousands of events, on a single DB connection shared with the workers.
- **Fix:** `LIMIT` queries.

### J5. low, could not check - recorder classpath under a packaged jar
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/wiring/WorkflowsWiring.java:84`.
- **Defect:** the recorder wrapper uses `java.class.path` and `RecorderMain`.
- **Scenario:** under a Spring Boot fat jar, `java -cp app.jar dev.joao.skeptic.app.RecorderMain` cannot find the class, so every recorded `gh` call at sync would fail.
- **Status:** fine under Gradle and tests. It depends on how APP-6 launches the app.

## APP-5 - MCP transport

I found no security defect. The checks I made:

- The order is loopback peer, then token, then method, media type and size. Every token failure gets the same bare 401.
- The token value is never logged or echoed.
- The scope comes only from the token.
- The body read is capped at limit + 1 bytes, and duplicate keys and trailing content are parse errors.
- Batches, `initialize` and notifications are handled without running tools.
- The `/mcp` exemption in `SessionTokenFilter` is an exact match on the decoded path. I tried `/mcp/`, `//mcp`, `/mcp;x=y` and encoded variants on paper and none reaches an `/api` controller.
- `Host`, `Origin` and `Sec-Fetch-Site` are checked on every path, which covers CSRF and DNS rebinding for browsers.

### P1. low - timed-out calls keep running and keep their slot, and the cap is global
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/mcp/ToolCallRunner.java:46`, `:74-78`.
- **Scenario 1:** a `submit_finding` that passes 30 s answers `timeout`, but the handler may go on to store the finding. The agent retries, and the result depends on the sink deduplicating by id.
- **Scenario 2:** eight slow calls from one job (for example heavy `grep`) leave every other token with `busy` until they return.
- **Fix:** a per-token share of the slots, and say in the timeout message that the call may still complete.
- **Confirmed by reading.**

### P2. low - overlay flag is hard-coded
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/wiring/McpWiring.java` (`SubmitTools.register(..., false)`).
- **Defect:** MCP-2's `skeptic.features.overlay` flag has no property behind it.
- **Status:** acceptable for M1. Note it as a follow-up for M4.

## Coordinator commits

The percent-encoding fix is right: the session filter now tests the decoded path, and the loopback filter makes no path test at all. Deduplication of jobs without a PR (`pr_number IS ?`) and the two poll loops work as described.

### C1. medium - cancel can overwrite a finished job
- **Where:** `modules/jobs/src/main/java/dev/joao/skeptic/jobs/internal/JobQueueImpl.java:249-266` against `:527-535`.
- **Defect:** `cancel` reads the status and then updates unconditionally. `succeed` and `fail` update outside `queueLock`.
- **Scenario:** `cancel` reads RUNNING, the worker sets SUCCEEDED and emits `succeeded`, then `cancel` writes CANCELLED, emits `cancelled` and returns true. For a review job that means a promoted review shown as cancelled, against §5.5 "Nothing is promoted".
- **Fix:** `UPDATE ... WHERE id = ? AND status IN ('QUEUED','RUNNING')` and return false on zero rows.
- **Confirmed by reading. Not reproducible deterministically from outside.**

### C2. medium - closing the queue neither cancels handlers nor stops their processes
- **Where:** `JobQueueImpl.java:310-346`, relied on by `modules/app/src/main/java/dev/joao/skeptic/app/wiring/JobsWiring.java` (`destroyMethod = "close"`).
- **Defect:** `close` marks running jobs INTERRUPTED and waits up to 10 s per executor, but never calls `context.cancel()`.
- **Scenario:** the context stops during a sync or, once WF-2 lands, a review. Shutdown blocks for up to 20 s, the handler carries on against a closed `DataSource`, and its `git`, `gh` or `claude` child survives the JVM. An orphaned `claude` keeps spending.
- **Fix:** cancel every running context in `close`. See also X1.
- **Confirmed by reading.**

### C3. low - both deterministic workers look only at the first queued job
- **Where:** `JobQueueImpl.java:431-451`.
- **Scenario:** an EXPORT for PR 5 is first in the queue while a REVIEW of PR 5 holds the PR lock. Both workers return empty every second, and SYNC jobs for other PRs wait for the whole review.
- **Status:** not reachable in M1, because no EXPORT handler exists yet.
- **Fix:** select the first job whose lock is free.
- **Confirmed by reading.**

### C4. low - a cancelled job that is still running no longer deduplicates
- **Where:** `JobQueueImpl.java:126-131`, `:262`.
- **Scenario:** cancel a running sync and then enqueue the same sync. With two workers the new job starts while the old handler is still in its current stage, so two syncs of one PR fetch into the main clone together.
- **Fix:** keep a cancelling job in the dedup set until its handler returns.
- **Confirmed by reading.**

### Seen in earlier code while tracing these (out of this wave's scope)
- `JobQueueImpl.java:446-468`: the PR lock taken by `tryLock` is not released on the budget-exceeded return.
- `JobQueueImpl.java:538-554`: cost reaches the ledger only on the success path, so failed and aborted AI runs do not count against the per-PR cap.
- `JobQueueImpl.java:129`: NEEDS_ATTENTION and INTERRUPTED jobs count as live for deduplication, so a "restart" of the same review returns the dead job.

## Cross-cutting

### X1. medium - nothing stops `claude` when the app stops
- **Where:** `RunExecution.java:177-179` (daemon threads, no shutdown path), with C2.
- **Scenario:** Ctrl-C on Skeptic during a review. The `claude` process keeps running against Vertex with its MCP server gone, until its budget or `maxDuration` (3 hours by default).
- **Fix:** have `ClaudeRunner` track live executions and expose `close()`, called from the Spring context, in addition to WF-2 honouring `context.isCancelled()`.
- **Confirmed by reading.**

### X2. low - `/api` trusts the bind address for "from this machine"
- **Where:** `modules/app/src/main/java/dev/joao/skeptic/app/security/LoopbackOnlyFilter.java:52-56`.
- **Defect:** the filter checks `Host`, `Origin` and `Sec-Fetch-Site`, but not the peer address. Only `McpController` checks `getRemoteAddr`.
- **Scenario:** `server.address` is overridden in `~/.config/skeptic/application.yml`. A LAN peer sending `Host: localhost` can then read every GET endpoint, which needs no token, including `index.html` with the session token.
- **Fix:** move the peer check from `McpController.fromLoopback` into the filter.
- **Confirmed by reading.**

### X3. low - time not through `Clock`
- **Where:** `RunExecution.java:276`, `:317`, `:463`, `:489`, and `modules/app/src/main/java/dev/joao/skeptic/app/mcp/McpProtocol.java:166`.
- **Defect:** these use `System.nanoTime()` and `Thread.sleep` for deadlines.
- **Effect:** `MutableClock` cannot drive the expansion and duration timeouts, which is part of why A8's tests use wall time. This is a convention breach, not a bug.

### Conventions checked and clean
- No cross-module `.internal` imports in `ai`, `mcp`, `app`, `jobs`, `workflows`, `findings` or `analyse`.
- Every new package has `@NullMarked`.
- No `com.fasterxml.jackson` databind in the new code.
- No `ProcessBuilder` outside `cli`.
- Spring appears outside `app` only as `spring-jdbc` and `TransactionTemplate` in the store modules, which predates this wave.

## Test counts observed

Re-run in this session with `cleanTest` then `test` (`workflows` with `--rerun`), read from `modules/<m>/build/test-results/test/*.xml`:

| Module | Result files | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|---|
| ai | 18 | 186 | 0 | 0 | 0 |
| mcp | 23 | 215 | 0 | 0 | 0 |
| app | 26 | 164 | 0 | 0 | 0 |
| jobs | 5 | 56 | 0 | 0 | 0 |
| workflows | 7 | 42 | 0 | 0 | 0 |

`CI=true ./gradlew :ai:check :mcp:check :app:check :jobs:check :workflows:check` was also green (architecture rules and spotless included).

## Not checked, and why

- **Live behaviour:** `LiveSandboxTest`, `McpLiveTest`, the real sandbox, real `claude` argv parsing, and the real transcript shape. All need `claude` and the network, which the constraints forbid.
- **Real skill format:** whether the real `SKILL.md` uses a bare ` ``` ` fence under `## Input`, as `ExpansionCheck` requires. The real skill lives under `~/.claude*`, which I did not read.
- **`--max-budget-usd` on resume:** whether it counts a resumed session's earlier cost.
- **`bin/check` in full:** frontend lint, prettier and the OpenAPI lint were not run. Only the Gradle checks of the five modules were.
- **Races C1 and J1:** argued from the code, not reproduced.
- **Earlier-wave code:** MCP-1 read tools, the token issuer, `rundir` and the shim were read only where this wave calls them.
- **J5:** the packaging does not exist yet.

## Verdict

| Work package | Verdict | Fix before building on it |
|---|---|---|
| AI-4 | sound with fixes | A1 before WF-2 uses the runner. A2 and A3 before the first unattended review. |
| MCP-2 | sound with fixes | Nothing blocking. M1 before large PRs. M2 to M4 are small. |
| APP-2 | sound with fixes | J1, together with C1 in the queue. |
| APP-5 | sound | P1 is a refinement. |
| Coordinator commits | sound with fixes | C1 and C2 before WF-2 registers the review handler. |
