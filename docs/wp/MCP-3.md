---
id: MCP-3
milestone: M3
depends: [GRF-1, IDX-1, FIX-15, MCP-1]
module: mcp
owns:
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/nav/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/nav/**"
  - "modules/mcp/src/test/resources/nav/**"
  - "contracts/mcp-tools.json"
sec: true
status: ready
---

**Goal:** the agent's code-navigation MCP tools (DESIGN §8.1), backed by `CodeIntel` and `CodeFacts` at the job's pinned commits.

**Read:** DESIGN §8, §8.1, §9, §14, IMPLEMENTATION §2-5 and §8, `modules/mcp/README.md` (registry, output budget, scoping), `contracts/mcp-tools.json` (the `symbol`, `definition`, `callers`, `callees`, `overrides`, `paths_to_entry_points`, `call_graph_diff`, `compile_errors`, `tests_for`, `plan`, `unit`, `overlay` entries), `core.code` (including FIX-15's `CallerResult`, `PathResult`, `GraphDiff.truncated` and `notReady`), the `graph` and `index` READMEs, `CLAUDE.md`.

**Consumes (do not edit):** `core.code` (`CodeIntel`, `CodeFacts`, `IndexStatus`), `mcp.read` registry and its output budget. Ask the coordinator for `core.code` changes.

**Deliver:**
- `symbol`, `definition`, `callers`, `callees`, `overrides`, `paths_to_entry_points`, `call_graph_diff`, `compile_errors`, `tests_for` registered through `NavTools.register(registry, intel, facts, ...)`, each scoped to the job's base or head (the `side` argument), never another commit.
- When the commit is not indexed or indexing failed, say so plainly with the index status, never an empty list that reads as "no callers" (DESIGN §9.4). Truncated results say they were cut.
- Confidence and "via" marks on every call site, name-based edges labelled as such, and the "no callers found" note listing possible reasons (reflection, Spring wiring, unresolved types).
- `plan`, `unit` and `overlay` need M4 (ANA-2, OVL-1): register them only behind a flag, off by default, answering "not available yet" if called.

**Acceptance:**
- Schema conformance for every new tool against `contracts/mcp-tools.json` (outputs validate, inputs match the contract), results match `StubCodeIntel` scenarios.
- A tool can't reach another job's commit (scoping test as in MCP-1's `TokenScopingTest`).
- Not-indexed, failed and truncated cases each have a test.

**Checks:** `CI=true ./gradlew :mcp:check`, `bin/check`, `bin/check-ownership MCP-3`.
