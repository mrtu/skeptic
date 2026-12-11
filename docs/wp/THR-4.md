---
id: THR-4
milestone: THR
depends: [THR-2, THR-3]
module: workflows
owns:
  - "modules/workflows/**"
  - "modules/jobs/**"
  - "fixtures/workflows/**"
  - "fixtures/jobs/**"
sec: true
status: ready
---

**Goal:** the agent's turn as a job (`docs/design/finding-threads.md` §2, §8): the `ASK` handler for a finding (prepare the context, run `claude` through the ask run directory, seal the reply and proposals, write system messages for every other ending), charged to the PR head's cost cap, on a second AI lane so a reply never waits for a review. Runs an agent over untrusted text, so it is security-sensitive.

**Read:** `docs/design/finding-threads.md` (§2, §3.2, §7, §8), THR-2 and THR-3 reports, DESIGN §5, §7, §14, IMPLEMENTATION §2-5 and §8, `modules/workflows/README.md` (Review: prepare, run, interrupt and resume, settings, reason codes, Live trace), `modules/jobs/README.md` (executors, cost, events), `ReviewHandler`, `ProgressListener`, `internal.trace.TraceSteps`, `CLAUDE.md`.

**Consumes (do not edit):** `core` (`JobType.ASK`, `AskScope`, `AskSink`), `findings` (`Threads`, `PendingEdits`, the `AskSink` implementation, `FindingQuery`, anchors, `NoUnattributedEvents`), `ai` (`askBuilder`, `Invocations.ask`, `ClaudeRunner`), `mcp.auth`, `fixtures/fake-claude` `ask-*` scenarios.

**Deliver:**

- **`workflows.ask.AskHandler`** for `JobType.ASK` with `target: FINDING` (any other target `INVALID_PARAMS`). Stages `prepare`, `run`, `seal`.
  - **Prepare:** params `{target, finding, message}`, the message must be the thread's latest user message. Pins the PR's latest synced head. Needs the pre-flight gate open and budget left. Writes the `AskSpec`: the finding (fields, severity, status, anchors re-mapped to the head with their state), each anchor's lines with 20 around read from git by SHA, the latest 20 messages, a byte copy of the review file. Issues an `AskScope` token valid for the run.
  - **Run:** `claude` with `min(skeptic.ask.budget-usd, what remains under the PR cap)`, `TraceStep` events through the existing listener, cost recorded through `JobContext.recordCost` whatever the ending.
  - **Seal:** `AskSink.seal(job)`, then the reply is the agent message (`head` the pinned head, `replyTo` the user message). No reply: a `SYSTEM` message "The agent gave no reply". Failed, aborted, budget exceeded, cancelled, interrupted: a `SYSTEM` message in Skeptic's fixed words with the reason code, never model text. Proposals of a job that ended without a reply stay, attached to the system message. The token is revoked.
  - **No resume:** an interrupted ask ends `INTERRUPTED` and the UI offers to ask again (a fresh session, §2.2).
- **`ask_run`** (workflows migration): job, finding, message, session, model, effort, cost, outcome, reason.
- **Settings:** `skeptic.ask.model` (default the review model, within `allowed-models`), `skeptic.ask.effort` (default `low`), `skeptic.ask.budget-usd` (default 1), `skeptic.ask.max-duration` (default 5 minutes), validated at start.
- **`jobs`:** a second AI lane of one worker that claims only `ASK`, so a review and a reply run at once and two replies never do. Dedup on (type, PR, head, params hash) as today. At most one `ASK` queued or running per finding and three per PR (`ASK_RUNNING`, `ASK_QUEUE_FULL`).
- Install `NoUnattributedEvents` for the workflows tests.
- README section "Ask (THR-4)".

**Acceptance (fake-claude only):**

- `ask-reply`: one agent message with the job, head and cost, the `ask_run` row, `MESSAGE_POSTED` events by `ASK_JOB`.
- `ask-propose`: proposals stored `PROPOSED`, attached to the reply, `PROPOSAL_MADE` events, nothing pending, nothing exported, the review file's bytes unchanged.
- `ask-no-reply`, `budget-exceeded`, `crash`, `canary-breach`, a cancel and a shutdown each end with the right status and one `SYSTEM` message, and spend is recorded.
- `ask-injection`: the reply and proposals are stored as given, the attempt to propose on another finding is refused by scope, no file outside `work/` changed, the review file unchanged.
- Budget: with 0.40 USD left under the cap the call gets `--max-budget-usd 0.4`, with none the job ends `BUDGET_EXCEEDED: NO_BUDGET` before `claude` starts.
- Lanes: with a review running (a fake-claude scenario that waits on a latch), an ask starts and finishes. A second ask waits. A fourth on one PR is refused.
- The prepared `context/` files for a fixture finding match goldens, including a stale review (finding at an older head).

**Out of scope:** the REST API and MCP transport (THR-5), UI.

**Checks:** `bin/build-slot env CI=true ./gradlew :workflows:check :jobs:check`, `bin/build-slot bin/check`, `bin/check-ownership THR-4`. An optional `live` test, run only on request with a 0.50 USD budget, records its cost in `docs/COSTS.md` (coordinator).

**Report:** what was built, deviations, contract change requests, follow-ups. A security review follows before merge.
