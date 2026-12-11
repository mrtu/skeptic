---
id: ANA-2
milestone: M4
depends: [ANA-1, ANA-3, GRF-2, IDX-2, OVL-1]
module: analyse
owns:
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/impact/**"
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/internal/impact/**"
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/plan/**"
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/internal/plan/**"
  - "modules/analyse/src/main/resources/analyse/plan/**"
  - "modules/analyse/src/test/resources/impact/**"
  - "modules/analyse/src/test/resources/plan/**"
  - "modules/analyse/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/plan/**"
  - "contracts/openapi.yaml"
  - "contracts/mcp-tools.json"
  - "contracts/CHANGELOG.md"
sec: false
status: ready
---

**Goal:** impact, review units, risk and the plan (DESIGN §6.4, §6.6), plus the tier 3 and tier 4 facts (DESIGN §6.7) that no earlier package delivered. The output is a `core.plan.Plan` with a context bundle per unit, which WF-5 stores and serves through `PlanSource`, the `plan` and `unit` MCP tools and `/api/prs/{n}/units`.

**Read:** DESIGN §6.3-6.7, §8.1 (`plan`, `unit`), §9.4-9.6, §11.2 (Plan), IMPLEMENTATION §2-5 and §8, `modules/analyse/README.md`, ANA-1's `changes`, ANA-3's `signals` (`SignalRunner`, `SignalWeights`), GRF-2's cross-cutting answers, `core.plan`, `core.facts` (`FactKind` tier 3 and 4, `FactProvider`), `core.overlay.OverlayQuery`, `contracts/mcp-tools.json` (`plan` and `unit` outputs), `contracts/openapi.yaml` (`Plan`, `ReviewUnit`, the bundle schema), `CLAUDE.md`.

**Consumes (do not edit):** `core.code`, `core.plan`, `core.facts`, `core.overlay`, `FindingQuery`, ANA-0, ANA-1 and ANA-3 packages.

**Fakes:** `StubCodeIntel`, `InMemoryCodeFacts`, `InMemoryOverlay`, `InMemoryFindings`, `InMemoryGit`.

**Deliver:**
- **Impact** per changed symbol (`impact.ImpactAnalyser`): callers breadth first to depth 8 or the first entry point, with "via" marks, entry points reached with one shortest path each, callees, the symbol's graph diff, tests that reach it (paths from `TEST` entry points), overlay notes and the cross-cutting marker ("affects every GraphQL field it wraps (N)"). Index not ready or truncated answers are carried as such, never as "nothing".
- **Units:** one per changed named member, grouped when one changed member only calls another changed one in the same type, or when a whole type is added. Non-Java files grouped by layer. Each unit's bundle in the contract's bundle shape, matching the `unit` MCP output (hunks, enclosing code, callers, callees, graph diff, tests, signals, overlay) plus change kinds per symbol for the Flow tab, capped in size.
- **Risk** exactly as DESIGN §6.6, weights in a resource file: layer weight, `log(1 + callers)`, entry points reached, sum of signal weights, the no-test term, minus the test-only or docs-only term. Ties broken by path then symbol id, so the order is deterministic.
- **Plan** (`plan.PlanBuilder`): units in risk order, PR-wide signals, the user's pending decisions from `FindingQuery`, verifier verdicts as an empty list until Phase 5, Bazel results absent.
- **Facts providers** for tiers 3 and 4: `CHANGED_SYMBOL` with callers counts, `TEST_REACH`, `UNTESTED_SYMBOL`, `NEW_COMPILE_ERROR` (errors at head not at the merge-base), `CHANGE_KIND`, `ENTRY_POINT_REACHED`, `GRAPH_DIFF`, `RISK`, each with its source and commit, so the addendum summary carries them.
- **Stories for Explain** (`docs/design/explain-mode.md` §5, §7 and the user's decisions): `Plan.stories`, one per entry point reached by changed code, named by the entry point. Each has its call tree: the steps from the entry point to every changed symbol in order, folded runs of unchanged calls, cross-cutting wrappers as one node, and each edge's provenance (`resolved`, `by-name`, `overlay`). It also has its units and its risk, and the highest-risk branch comes first. Changed code on no path is grouped as one "not on any path" story per layer. `source` is `index` until overlay flows exist (OVL-3, OVL-4), and the code takes `overlay` and `both` as inputs so that plugging flows in later needs no contract change. The contract change is additive (`Plan.stories` in `openapi.yaml` and the `plan` MCP output), with a CHANGELOG row.

**Acceptance:**
- Scenario tests per impact element, including a cross-cutting change, a dispatch caller, an index-not-ready side and a truncated search.
- Golden risk ordering for a fixture PR of about a dozen changed symbols across layers, and a test per term of the formula.
- Unit grouping cases, bundle size cap, bundle validates against the `unit` output schema.
- Stories: a golden set for the fixture PR (two entry points sharing a changed service, a cross-cutting wrapper, a non-Java layer), with deterministic order.
- Golden `facts.json` additions for the tier 3 and 4 providers, summary still under the token cap.

**Out of scope:** storage, the job and serving (WF-5), verifier verdicts and Bazel results (Phase 5), tier 2 remapped findings.

**Checks:** `CI=true ./gradlew :analyse:check`, `bin/check`, `bin/check-ownership ANA-2`.
