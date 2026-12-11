---
id: THR-5
milestone: THR
depends: [THR-4]
module: app
owns:
  - "modules/app/**"
  - "fixtures/app/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/thread/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/ask/**"
  - "modules/findings/src/test/java/dev/joao/skeptic/findings/**/Ask*.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/finding/AskSink.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/finding/AskSinkContract.java"
  - "modules/findings/build.gradle.kts"
sec: true
status: ready
---

**Goal:** serve threads, proposals, history and rollback (`docs/design/finding-threads.md` §6, §7): the REST endpoints, the ask's wiring and settings, and the MCP transport routing an ask token to the ask registry. Every mutation is a state change driven from the browser over untrusted text, so it is security-sensitive.

**Read:** `docs/design/finding-threads.md` (§3, §4.3, §5, §6, §7), THR-1 to THR-4 reports, DESIGN §11.4, §13, §14, IMPLEMENTATION §2-5 and §8, `modules/app/README.md` (session token, PR endpoints, `ReviewHistory`, jobs, trace), `EditsController`, `FindingsController`, `FindingJson`, `McpWiring`, `ReviewWiring`, `contracts/openapi.yaml` (the THR schemas), `CLAUDE.md`.

**Consumes (do not edit):** the contract, `findings` (`Threads`, `PendingEdits`, `FindingEvents`, rollback), `workflows.ask`, `mcp.ask`, `mcp.auth`, `jobs`.

**Deliver:**

- **Endpoints** of §6: thread read and post (`ask: true` enqueues the `ASK` with `{target: FINDING, finding, message}`, refusals `ASK_RUNNING`, `ASK_QUEUE_FULL`, `THREAD_FULL`, `BUDGET_EXHAUSTED`, `PREFLIGHT_NOT_PASSED`, 400 over the limits), accept and reject (`PROPOSAL_STALE`, 404, 409 on a decided proposal), finding events and PR activity (paged by id, filtered by actor kind and operation, the activity merging `FindingEvents.ofPr` with `ReviewHistory`'s runs), rollback preview and apply (`ROLLBACK_PLAN_CHANGED`). `REOPEN_NEEDS_NEW_ID` names the re-add alternative.
- `Finding.proposals` and `threadSize`, `PendingEdit` and `ClosedEdit` `origin`, `rationale`, `message`, `proposedBy`, the new states and kinds, in `FindingJson`.
- `Meta.askModel`, `askEffort`, `askBudgetUsd`. `remainingUsd` on the thread from the cost ledger of the PR's latest synced head.
- **Wiring:** `skeptic.ask.*` in `SkepticProperties` with start-up checks, the `AskHandler` and lane in `JobsWiring` and a new `AskWiring`, `EditsController.WRITERS` unchanged (an ask writes no file).
- **MCP routing:** a bearer token resolved to an `AskScope` is served `AskTools`' registry, one resolved to a `ReviewScope` the review's, an unknown one 401 as today.
- Every mutation behind `LoopbackOnlyFilter` and `X-Skeptic-Session`. Install `NoUnattributedEvents` for the app tests. Move the operations from `pending-operations.txt` to `implemented-operations.txt`.
- README section "Threads, proposals and history (THR-5)".

**Acceptance:**

- OpenAPI response validation for every new operation, success and each problem code.
- Each mutation without the session token is 403, with a foreign `Origin` 403, and a GET never changes state (a test compares the event count before and after each GET).
- End to end on the fixture PR with fake-claude `ask-propose`: post with `ask: true`, the job runs, the thread shows the reply and the proposal, accept makes a pending edit, `POST /export` writes it as a `human pass`, and the finding's events list each step with its actor.
- `ask-injection` end to end: the stored reply is served byte for byte as JSON (no HTML escaping assumptions), the review file unchanged, no request leaves the machine (the test's HTTP client records none).
- An ask token on `/mcp` lists only the ask tools, a review token only the review's.
- Rollback preview then apply on a fixture history, then export, and `ROLLBACK_PLAN_CHANGED` after an edit in between.
- Activity paging is stable while new events arrive.

**Out of scope:** the UI (THR-6, THR-7), whole-file restore (THR-8).

**Checks:** `bin/build-slot env CI=true ./gradlew :app:check`, `bin/build-slot bin/check`, `bin/check-ownership THR-5`.

**Report:** what was built, deviations, contract change requests, follow-ups. A security review follows before merge.

**Added by the coordinator (2026-12-11), from the THR-2 and THR-4 reports:**
- **Wiring THR-4:** register `AskHandler` with its `Ports`, route ask tokens to `AskTools.createRegistry` once per job, enqueue with `AskParams.toJson()` and the latest synced head, and map `JobRefusedException.code()` (`ASK_RUNNING`, `ASK_QUEUE_FULL`) to problem codes.
- **Wiring THR-2:** map `EditOutcome.Refused.code` to the problem code, pass the shared `reopenProbe` to `pendingEdits`, `exporter` and `rollbacks` (the default refuses), and serialise the anchor and reopen kinds in `FindingJson`.
- **Proposals of an ask that ended without a reply** attach to its system message. Add `AskSink.attach(job, messageId)`, or an equivalent, with an `AskSinkContract` case, and implement it in findings.
- **Attribution:** install `NoUnattributedEvents` in the app suite, and pass actors from every app path that changes findings.
- **`findings`:** gets `cli` as a test dependency, so `ExportLintSkillTest` drops its local `JdkProcessRunner`.
- **Parallel work:** WF-5 owns `AnalyseWiring.java`, `McpWiring.java` and their tests in `modules/app`. Don't edit them, and ask through the report if you need a change there.
