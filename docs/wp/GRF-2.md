---
id: GRF-2
milestone: M4
depends: [GRF-1, FIX-15, FIX-18, FIX-20, FIX-22]
module: graph
owns:
  - "modules/graph/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/code/PathResult.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/code/CallerResult.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/code/CrossCutting.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/CodeIntelContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/StubCodeIntel.java"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/code/**"
  - "modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/nav/PathsHandler.java"
  - "modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/nav/CallersHandler.java"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/nav/**"
  - "contracts/openapi.yaml"
  - "contracts/mcp-tools.json"
sec: false
status: ready
---

**Goal:** the parts of DESIGN §6.4 and §9.4 that GRF-1, FIX-15, FIX-18 and FIX-20 did not build: cross-cutting handling, so a change to a wrapper such as `CommonFetchers.sync` is reported as "affects every GraphQL field it wraps (N)" instead of traced, and a performance test on a 50,000-edge graph. Callers with dispatch, `searchPaths`, `graphDiff`, truncation, snapshots and interrupts exist already: don't rebuild them.

**Read:** DESIGN §6.4, §9.4, §9.5 (cross-cutting symbols), §11.2 (Flow), IMPLEMENTATION §2-5 and §8, `modules/graph/README.md` (semantics and limits), `core.code` (`CodeIntel`, `PathResult`, `CallerResult`, `EntryPointFact`), the IDX-2 brief (detail keys: `wrapper`, `via`, `type`, `field`), `contracts/openapi.yaml` (`CallSites.crossCutting` already exists and is never filled, `EntryPaths`), `contracts/mcp-tools.json` (`callers`, `paths_to_entry_points`), `CLAUDE.md`. FIX-22 owns `modules/graph/**` until it merges: start after it. IDX-2 runs in parallel: build against `InMemoryCodeFacts` entry points that follow its detail convention.

**Consumes (do not edit):** `CodeFacts`, `InMemoryCodeFacts`, `CodeFactsContract`, `EntryPointFact`, the rest of `core.code`.

**Coordinator grants:** additive changes only. A new `core.code.CrossCutting` record (symbol, kind, wraps count, a sample of wrapped entry points, note), an optional `crossCutting` on `PathResult` and `CallerResult` with the old constructors kept, contract tests and the stub to match. In `contracts/openapi.yaml` only `EntryPaths` (a `crossCutting` like `CallSites.crossCutting`, which you may extend additively). In `contracts/mcp-tools.json` only the `callers` and `paths_to_entry_points` outputs. In `app/api/code` and the two MCP handlers, only the mapping of the new field.

**Deliver:**
- **Which symbols are cross-cutting** at a commit: an entry point with `crossCutting = true` (filters, error handlers), a method named by any entry point's `detail.wrapper`, and a lambda or anonymous class inside one. Computed once per `READY` commit beside the entry point cache.
- **Paths:** `searchPaths` from a cross-cutting symbol returns no traced paths and a `CrossCutting` with how many entry points it wraps, their kinds and a sample. A path search that climbs into a cross-cutting symbol from below stops there and reports it, instead of tracing through the wiring methods that merely register fetchers. For a filter or error handler, `wraps` counts the REST and GraphQL entry points and the note says "every matching request", since URL patterns are not modelled.
- **Callers:** `searchCallers` of a cross-cutting symbol lists callers as now and sets `crossCutting`.
- **Depth:** the default path depth is 8 (DESIGN §6.4), as the API already says. "Expand" in the UI is a further `searchPaths` or `searchCallers` from a node on a path: document it, and test that expanding a path's top node continues past the cap.
- **Graph diff:** unchanged, unless the performance test shows a need.
- **Performance test** on a synthetic graph of 50,000 call edges (about 10,000 methods in layers, dispatch hierarchies, cycles, 500 entry points, two wrappers wrapping 400 fetchers): a path search at depth 8 from a deep symbol, a callers search of a hot symbol, and a whole-commit graph diff of two such commits differing by 1% of edges. Assert bounded reads (`CountingCodeFacts`) and generous time limits (for example 3 s and 10 s) so it never flakes, and print the measured times for your report.
- README: cross-cutting semantics and the expand rule.

**Acceptance:**
- Scenario tests over `InMemoryCodeFacts`: a changed `sync` reports the count of fetchers it wraps and traces none, a helper called only from inside `sync`'s lambda stops at `sync`, a changed filter and a changed error handler report "every matching request", an ordinary resolver change still gets its traced path, and a symbol that is not cross-cutting has no `crossCutting`.
- `CodeIntelContract` covers cross-cutting on the stub and on `GraphCodeIntel`.
- The performance test passes in `:graph:check`.
- API contract tests and MCP schema conformance pass with the new field, which is absent when not cross-cutting.

**Checks:** `CI=true ./gradlew :graph:check :core:check :mcp:check :app:check`, `bin/check`, `bin/check-ownership GRF-2`.
