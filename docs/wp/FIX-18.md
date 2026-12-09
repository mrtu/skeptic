---
id: FIX-18
milestone: M3
depends: [FIX-15, MCP-3, APP-4]
module: graph
owns:
  - "modules/index/**"
  - "modules/graph/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/nav/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/nav/**"
  - "modules/mcp/README.md"
  - "contracts/mcp-tools.json"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/code/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/CodeWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/McpWiring.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/code/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/CodeFactsContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/CodeIntelContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryCodeFacts.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/StubCodeIntel.java"
  - "fixtures/minispring/**"
  - "fixtures/index/**"
  - "fixtures/graph/**"
sec: true
status: ready
---

**Goal:** the index, graph and navigation-tool findings of `docs/reviews/waveM2c-review-fable.md` (FIX-15 and MCP-3 sections) before reviews run with the navigation tools.

**Read:** that review, the FIX-15, MCP-3 and APP-4 briefs and rows, the `index`, `graph` and `mcp` READMEs, `core.code`, `contracts/openapi.yaml` `/api/code/*`, DESIGN §9, `CLAUDE.md`. FIX-16 (findings, workflows) and UI-4 (frontend) run in parallel: don't touch `contracts/openapi.yaml` unless a `CodeIntel` result change forces it, and then only the code schemas.

**Coordinator grants:** additive changes to `core.code`, its fakes and contracts, and moving `CompileErrorSource` into `core.code` (a compile-error port that takes a path, M3-4).

**Deliver (each with a failing test first):**
- **M3-1 (medium):** `tests_for` on an indexed head with no `TEST` entry points falls back to treating `@Test`-annotated methods as tests (annotations are stored), else to the name match, and says which it used.
- **F15-2 and M3-2:** `references`, `callees` and `overrides` return results with `truncated`, carried through the MCP tools and the `/api/code` endpoints.
- **F15-1:** each `CodeIntel` query reads one snapshot (one read transaction), so a swap or prune mid-query can't read as empty.
- **F15-3:** filter reference kinds in SQL for the whole-commit diff, and cache the last diff per (base, head).
- **F15-4:** a skipped-unit count in `IndexStatus`, named in the empty-result reasons (tools and API).
- **M3-3:** a by-name fallback whose file listing fails answers `unavailable`, not an empty list.
- **M3-4:** compile errors read by path through the new `core.code` port.

**Acceptance:** each item has a test that fails without the fix. Schema conformance and the API contract tests stay green. `bin/check` green.

**Checks:** `CI=true ./gradlew :index:check :graph:check :mcp:check :app:check`, `bin/check`, `bin/check-ownership FIX-18`.
