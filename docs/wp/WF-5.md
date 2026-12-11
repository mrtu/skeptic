---
id: WF-5
milestone: M4
depends: [IDX-2, GRF-2, ANA-2, OVL-1, WF-4]
module: workflows
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/analyse/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/analyse/**"
  - "modules/workflows/src/main/resources/db/workflows/V020__*.sql"
  - "modules/workflows/src/test/resources/analyse/**"
  - "modules/workflows/src/main/java/dev/joao/skeptic/workflows/index/IndexScheduler.java"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/index/IndexScheduler*.java"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/plan/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/plan/**"
  - "modules/mcp/src/main/java/dev/joao/skeptic/mcp/nav/NavTools.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/AnalyseWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/McpWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/AnalyseWiring*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/McpPlan*.java"
  - "fixtures/workflows/analyse/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/mcp/McpToolsListTest.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/ReviewWiringTest.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/SyncMcpSeamTest.java"
  - "contracts/mcp-tools.json"
  - "contracts/CHANGELOG.md"
sec: false
status: ready
---

**Goal:** the `analyse` job (DESIGN §5.1, §6): after a sync, once the base and head are indexed, compute changes, impact, signals, units, risk and the tier 3 and 4 facts in idempotent stages, store the plan, and serve it to the agent through the `plan`, `unit` and `overlay` MCP tools.

**Read:** DESIGN §5, §6, §8.1, §9.5-9.6, IMPLEMENTATION §2-5 and §8, the `workflows` README (sync, index, `IndexScheduler`), the `analyse`, `index`, `graph`, `overlay` and `mcp` READMEs, `core.plan.PlanSource`, `StubPlanSource`, MCP-3's `NavTools.PENDING_TOOLS` and `NotYetHandler`, `contracts/mcp-tools.json` (`plan`, `unit`, `overlay`), `CLAUDE.md`.

**Consumes (do not edit):** `analyse` (ANA-0 to ANA-3), `graph`, `index` (including IDX-2's `entryPointCheck` and `SurfaceCheck`), `overlay` (OVL-1's reader and `OverlaySurfaces`), `jobs`, `core` ports.

**Coordinator grants:** in `IndexScheduler`, only the hook that enqueues `ANALYSE` for a PR once both its base and head are `READY`. In `NavTools`, only replacing the not-yet handlers of `plan`, `unit` and `overlay`. In `McpWiring`, only passing a `PlanSource` and an optional `OverlayQuery` to those tools (APP-7 provides the `OverlayQuery` bean, absent until it merges). Migration version 20 is yours, so WF-6 or a fix can't collide.

**Deliver:**
- `AnalyseHandler` for `JobType.ANALYSE`, deterministic, stages `changes`, `impact`, `signals`, `plan`, `facts`, each keyed by (PR, head, stage) and skipped when already complete, so a restart re-runs only the first incomplete stage (DESIGN §5.5, §6). Fails with a reason code when the snapshot is missing, ends `INDEX_NOT_READY` (retried by the scheduler hook) when an index is queued or indexing, and runs the text-only parts with the index marked unavailable when an index failed.
- Trigger: the `IndexScheduler` hook enqueues analyse when the last of a synced PR's base and head becomes `READY`, and at once after a sync when both already are. Deduplicated per (PR, head).
- `review_unit` storage (V020) and a stored `PlanSource` (`analyse.StoredPlans`), with the latest plan for an older head still readable.
- The `facts` stage rebuilds `facts.json` with tier 1 to 4 providers, and adds IDX-2's schema cross-check and the overlay `SurfaceCheck` mismatches as facts.
- MCP: `plan()` and `unit(id)` from the stored plan for the job's head ("analysis has not run for this head" when absent, never an empty plan). `plan()` also carries `userContext`: the REVIEW job's `params.context` (UX §3.5), the user's own text, control and bidi characters removed, absent when the job has none, so the guidance survives a long session. The `plan` output schema has no `additionalProperties: false`, so it validates; ask the coordinator to declare the field in `contracts/mcp-tools.json`. `overlay(symbol or module)` comes from `OverlayQuery` at the job's base, trimmed, untrusted text quoted. Outputs validate against `contracts/mcp-tools.json`.
- `AnalyseWiring` registers the handler and the `PlanSource` bean.

**Acceptance:**
- Fixture-repo integration test (minispring in a temporary repo, as WF-4's): sync, index both commits, analyse, then the plan has units in risk order with entry points from IDX-2, and `facts.json` has the tier 4 facts.
- Restart after each stage re-runs only what is incomplete. A second analyse of the same head is a no-op.
- `INDEX_NOT_READY` then success once the index lands. A failed index gives a plan marked index-unavailable.
- MCP schema conformance for `plan`, `unit` and `overlay`, a scoping test (another PR's plan is unreachable), and the not-yet-analysed answer.

**Out of scope:** `/api/prs/{n}/units` (APP-7 serves it from your `PlanSource` bean), the poller (APP-7), overlay write-back (OVL-2, WF-6).

**Checks:** `CI=true ./gradlew :workflows:check :mcp:check :app:check`, `bin/check`, `bin/check-ownership WF-5`.
