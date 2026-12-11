---
id: APP-7
milestone: M4
depends: [OVL-2, APP-2, GRF-2]
module: app
owns:
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/overlay/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/poller/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/OverlayWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/PollerWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/OverlayWiring*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/PollerWiring*.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/code/CodeIntelController.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/code/CodeJson.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/code/**"
  - "modules/app/src/test/resources/api/*.txt"
  - "modules/app/src/main/resources/application.yaml"
  - "contracts/openapi.yaml"
  - "contracts/mcp-tools.json"
  - "contracts/CHANGELOG.md"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/submit/Overlay*.java"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/submit/Overlay*.java"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/**/Overlay*.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/StoreWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/McpWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/mcp/McpWiringTest.java"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/**/SubmitInputHardeningTest.java"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/**/SubmitSchemaConformanceTest.java"
sec: true
status: ready
---

**Goal:** the overlay proposal endpoints (DESIGN §13), the plan endpoint `/api/prs/{n}/units`, overlay notes on symbols, the app's overlay beans, and the PR poller (DESIGN §5.4). Approving a proposal starts a job that writes to `repo-overlays`, so it is security-sensitive.

**Read:** DESIGN §5.3-5.4, §10, §11.1-11.2, §13, §14, IMPLEMENTATION §2-5 and §8, the `app` README, `contracts/openapi.yaml` (`/api/overlay/*`, `Proposal`, `NewFlow`, `/api/prs/{n}/units`, `Plan`, `Symbol.overlay`), `pending-operations.txt`, the `overlay` README (OVL-1 reader, OVL-2 `Proposals`), `McpWiring` (it already takes an optional `ProposalSink`), `IndexWiring` and `DailyTask` (scheduling on `Clock`), `GitHubCli` allow list (`gh search prs`), `CLAUDE.md`.

**Consumes (do not edit):** `overlay`, `jobs`, `cli`, `core.plan.PlanSource` (WF-5 provides the stored one, `StubPlanSource` in tests), the session-token filter and problem types.

**Coordinator grants:** in `contracts/openapi.yaml`, only the overlay paths and schemas and `/api/prs/{n}/units` (additive). In `api/code`, only filling `Symbol.overlay` from `OverlayQuery`. In `application.yaml`, only the `skeptic.overlay.*` and `skeptic.poller.*` defaults.

**Deliver:**
- `OverlayWiring`: `skeptic.overlay.checkout` (`OVERLAY_CHECKOUT_BASE`), `repo-overlays`, `overlay` CLI and `g_commit` paths, all absolute and checked at start, the reader as `OverlayQuery`, the proposal store as `ProposalSink` (so `McpWiring` stops using `RejectingProposalSink`), the applier, `OverlayModule.SCHEMA`. Without a configured checkout the overlay feature stays off and says why at `/api/meta`.
- Endpoints per the contract: list proposals by status, approve (409 while validation is not `ok`, enqueues `OVERLAY_APPLY`), reject with a reason, edit (re-validates), replace, and `POST /api/overlay/flow` (a user-drawn path through OVL-2's flow validator, kind `FLOW`, no job). Every mutating call needs the session token. Move the served lines from `pending-operations.txt` to `implemented-operations.txt`.
- (Moved to APP-8: `GET /api/prs/{n}/units`.)
- `Symbol.overlay` on definition and hover answers, from `OverlayQuery` at the viewed commit, trimmed.
- Poller: every 10 minutes on `Clock`, `gh search prs --review-requested=@me --state=open` through `GitHubCli` (plus a read-only `gh pr view <N> --json headRefOid` per PR if the search output lacks the head SHA), then a `SYNC` at poller priority for each PR whose head differs from its latest snapshot (analyse follows through WF-5). Off unless `skeptic.poller.enabled`. A `gh` failure is logged and retried at the next tick, never fatal.

**Acceptance:**
- OpenAPI contract test for every new operation, every response validated. Refusals: no session token, approve of a failing proposal, a flow whose question exists without replace, an unknown id.
- Units: a plan from `StubPlanSource` served, a missing plan a 404 with its reason.
- Poller test with `ScriptedProcessRunner`: new head enqueues a sync, unchanged head does nothing, failure logged, ticks follow the clock, disabled by default.
- Wiring test: with the overlay configured, `/mcp` lists the overlay tools and `submit_*` overlay calls reach the store.

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership APP-7`. A second review by a fresh agent with the diff and DESIGN §14 before merge.

**Added by the coordinator (2026-12-11), from OVL-2's report:**
- Add `OverlayModule.SCHEMA` to the app's migrator (`StoreWiring`, or wherever the schemas are listed), and use `OverlayModule.proposals(...)` as the `ProposalSink`.
- Move the MCP `overlay_flow` and `overlay_flag` contracts (`mcp-tools.json`) and MCP-2's `OverlayProposalHandler` to OVL-2's v1 flow shape: `entry` as a symbol id, steps as symbol ids with the edge kind (`call`, `dispatch`, `ref`, `via`, `skip`), name, description, notes up to 200 characters. Move the flag to its structured evidence. Keep a CHANGELOG row.
- AI-9 runs in parallel and owns `mcp.auth`, `app/mcp`, `JobsWiring` and the Explain parts of the contracts. Never touch its files, and resolve contract and CHANGELOG conflicts by keeping both sides.
