---
id: FIX-20
milestone: M3
depends: [FIX-18, APP-4, WF-4]
module: index
owns:
  - "modules/index/**"
  - "modules/graph/**"
  - "modules/store/**"
  - "modules/cli/**"
  - "modules/git/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/nav/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/nav/**"
  - "modules/mcp/README.md"
  - "contracts/mcp-tools.json"
  - "contracts/openapi.yaml"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/code/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/CodeWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/McpWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/IndexWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/DailyTask.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/CodeWiring*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/IndexWiring*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/McpNavigation*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/DailyTask*.java"
  - "modules/ai/src/main/java/dev/joao/skeptic/ai/internal/rundir/AddendumGenerator.java"
  - "modules/ai/src/test/java/dev/joao/skeptic/ai/rundir/AddendumGenerator*.java"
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

**Goal:** the index, graph, code API and process findings of `docs/reviews/waveM3-review-fable.md` (APP-4, FIX-18, WF4-2, WF4-5, X-2 and the code-side half of UI4-1), so the M3 exit check can run against the installed app.

**Read:** that review, the APP-4, FIX-18 and WF-4 briefs, the `index`, `graph`, `mcp`, `store`, `cli` and `app` READMEs, `core.code`, `contracts/openapi.yaml` `/api/code/*`, DESIGN §9, `CLAUDE.md`. FIX-19 (findings, jobs, workflows) runs in parallel. FIX-21 (frontend) follows and renders what you add.

**Coordinator grants:** additive `core.code` changes, the code schemas in `contracts/openapi.yaml` (only those), and the `ai` addendum for APP4-6.

**Deliver (each with a failing test first):**
- **APP4-1 (medium):** several read connections for the index (WAL readers), a short acquire timeout mapped to a 503 in the API and a clear MCP error, and an interrupt or deadline check in the long searches. A test where a hover answers while a long search holds a snapshot.
- **APP4-2 (medium):** when a commit has only `MAIN` entry points, `/entry-paths` and the tests section say so (a reason), and tests come from `@Test` annotations as `tests_for` does. Shared with the MCP tool.
- **UI4-1 (code side):** `/api/code/{sha}/file` answers with the commit's `IndexState` (the contract's optional `indexed` becomes the state), so the UI can say not indexed.
- **APP4-3:** known means declared or referenced on `entry-paths`, `callees`, `overrides`.
- **APP4-4:** results carry the status they read. `graph-diff` of an unknown symbol is a 404 like the others.
- **APP4-5:** a position falls back to the enclosing declaration only inside its `namePosition`, otherwise empty.
- **APP4-6:** `skeptic.features.navigation` turns the nine tools off, and the addendum and `tools/list` agree.
- **F18-1:** a tool handler reads its gate and query in one snapshot, or compares the run read with each result.
- **F18-2:** `tests_for(path)` on a `.java` file with no symbols falls back to the name match and names the skipped count.
- **F18-3:** duplicate types count as skipped, and `IndexState` carries the count so a non-empty list can be flagged incomplete.
- **F18-4:** `LIMIT maxResults + 1` in SQL for references, and one computation per whole-commit diff key.
- **WF4-2:** `ProcessRunner.start` honours `stdoutFile` (or drains stdout), and the child's log lands in `index.log`.
- **WF4-5:** the nightly ticks on `Clock` (every few minutes, compare with the next due time), not a fixed-rate delay.
- **X-2:** process pipes are read on platform threads (or `CappedReader.finish` is bounded), and test harnesses close their git readers.
- **Smaller:** `IndexStore.ready` checks the run is still `INDEXING`. `skeptic.index.*` read through `SkepticProperties`.
- **Contracts:** add tests for `snapshot`, `references(commit, kinds)` and the truncation flags to `CodeFactsContract` and `CodeIntelContract`.

**Acceptance:** each item has a test that fails without the fix. API contract and MCP schema tests green. `bin/check` green.

**Checks:** `CI=true ./gradlew :index:check :graph:check :store:check :cli:check :git:check :mcp:check :ai:check :app:check`, `bin/check`, `bin/check-ownership FIX-20`.
