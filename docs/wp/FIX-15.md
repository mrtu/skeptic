---
id: FIX-15
milestone: M3
depends: [IDX-1, GRF-1]
module: index
owns:
  - "modules/index/**"
  - "modules/graph/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/code/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/CodeFactsContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/CodeIntelContract.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryCodeFacts.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/StubCodeIntel.java"
  - "fixtures/minispring/**"
  - "fixtures/index/**"
  - "fixtures/graph/**"
sec: false
status: ready
---

**Goal:** the index and graph findings of `docs/reviews/waveM2b-review-fable.md` (IDX-1 and GRF-1 sections) and the contract requests IDX-1 and GRF-1 made, before MCP-3 exposes these to the agent.

**Read:** that review, the IDX-1 and GRF-1 rows of `docs/WORK.md`, `docs/wp/IDX-1.md`, `docs/wp/GRF-1.md`, the `index` and `graph` READMEs, `core.code`, DESIGN §9, `spikes/s1/REPORT.md`, `CLAUDE.md`. Never touch `~/.skeptic` or the user's netspring checkout. The netspring smoke may read `~/.skeptic/repo` read-only through a temporary export, as IDX-1 did.

**Coordinator grants:** additive changes to `core.code`, its fakes and contracts.

**Deliver (each with a failing test first):**
- **I-1 (high):** fallback names from the name node only, and per-unit failure becomes a note, never a failed commit. **I-2:** catch `StackOverflowError` in the bind. **I-3:** override edges for interface methods implemented by inheritance. **I-4:** anonymous super-constructor ids from the declaration. **I-5** to **I-9**, including `prune` never touching an `INDEXING` commit, `AUTOINCREMENT`, failing on a failed tree listing, and swapping a re-index in only on `ready`.
- **I-10:** align `fixtures/minispring/expected.json` ids with §9.3 and compare without normalising, check its `compilation` and `examples` sections. Fix the `CodeFactsContract.handlesMethodReferences` source line (a real `this::process`).
- **G-1:** mark super calls in the facts and don't expand them. **G-2:** the result cap bounds the work. **G-3:** carry `truncated` in results (a `core.code` change). **G-4:** diff lambda edges by the nearest named method. **G-5:** a symbol-filtered, capped diff. **G-6, G-7, G-8, G-9.** `InMemoryCodeFacts.symbolAt` honours the column, and `symbol(commit, id)` is explicit about absence.

**Checks:** `CI=true ./gradlew :core:check :index:check :graph:check`, `CI=true ./gradlew :index:netspringTest`, `bin/check`, `bin/check-ownership FIX-15`.
