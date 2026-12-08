---
id: GRF-1
milestone: M3
depends: [FND-3]
module: graph
owns:
  - "modules/graph/**"
  - "fixtures/graph/**"
sec: false
status: ready
---

**Goal:** `CodeIntel` queries over `CodeFacts` (DESIGN §9.4): definition, hover, references, callers with dispatch expansion, callees, overrides.

**Read:** DESIGN §9.2-9.5, §8.1 (the MCP tools that will call this), IMPLEMENTATION §2-5 and §8, `modules/graph/README.md`, `core.code` (`CodeIntel`, `CodeFacts`, `CallSite`, `Confidence`, `Edge`, `Hover`, `SymbolFact`, `ReferenceFact`, `CodeIntelContract`, `InMemoryCodeFacts`, `StubCodeIntel`), `spikes/s6/REPORT.md` for what name-based edges look like, `CLAUDE.md`.

**Consumes (do not edit):** `core.code` and its fakes and contracts. IDX-1 builds the real `CodeFacts` in parallel: build and test against `InMemoryCodeFacts` only. Ask the coordinator for any `core.code` change.

**Deliver:** a `CodeIntel` implementation: definition and hover (signature, Javadoc), references, callers with dispatch expansion (calls through an interface or a superclass method reach the overrides, marked with confidence), callees, overrides, with lambdas and method references handled, unresolved types reported rather than guessed, bounded depth and result counts.

**Acceptance:** `CodeIntelContract` passes over `InMemoryCodeFacts` scenarios you add: dispatch through interfaces and abstract classes, lambdas, method references, unresolved types, cycles, depth limits.

**Checks:** `CI=true ./gradlew :graph:check`, `bin/check`, `bin/check-ownership GRF-1`.
