---
id: APP-4
milestone: M3
depends: [GRF-1, IDX-1, FIX-15, APP-3]
module: app
owns:
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/code/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/CodeWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/McpWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/IndexWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/mcp/McpToolsListTest.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/code/**"
  - "modules/app/src/test/resources/api/**"
  - "contracts/openapi.yaml"
sec: true
status: ready
---

**Goal:** the code intelligence endpoints (DESIGN §11.3, §13) behind the UI's Monaco providers: definition, hover, references, callers, callees, overrides, entry paths, graph diff.

**Read:** DESIGN §9, §11.3, §13, §14, `contracts/openapi.yaml` (`/api/code/{sha}/*`), the `graph` and `index` READMEs, `core.code` (FIX-15's result records), APP-3's `CodeController` (`/api/code/{sha}/file`, pinned-commit check), `CLAUDE.md`.

**Consumes (do not edit):** `core.code`, `graph`, `index`. APP-3's `CodeController` is merged: extend it in your package, keeping its pinned-commit and path checks for every new endpoint.

**Deliver:** the `/api/code/{sha}/definition`, `hover`, `references`, `callers`, `callees`, `overrides`, `entry-paths`, `graph-diff` endpoints per the contract, with the index status on every answer (not indexed, indexing, failed, ready), truncation flags, confidence and "via" marks, and the "no callers found" reasons. `CodeWiring` builds `SqliteCodeFacts` and `GraphCodeIntel` beans for the app. Contract additions for what the contract lacks (index status, truncation).

- Register MCP-3's navigation tools in `McpWiring.tools(...)` with `NavTools.register(...)`, using your `CodeIntel` and `CodeFacts` beans and a `CompileErrorSource` over the index store, flag off for `plan`, `unit` and `overlay`. Update `ReviewWiring.serverTools` so the start-up check expects the nine new tools.

**Acceptance:** OpenAPI contract test for every endpoint, a refusal test for a commit no synced PR pinned, not-indexed and truncated cases, coverage lists updated.

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership APP-4`.
