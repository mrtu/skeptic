---
id: REF-4
milestone: REF
depends: [REF-1, AI-9]
module: mcp, findings, workflows, app
owns:
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/graphnote/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/graphnote/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/explain/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/explain/**"
  - "modules/mcp/src/main/java/dev/joao/skeptic/mcp/submit/SubmitTools.java"
  - "modules/mcp/src/main/java/dev/joao/skeptic/mcp/ask/**"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/**/GraphNote*.java"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/**/Explain*.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/graphnote/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/graphnote/**"
  - "modules/findings/src/main/resources/db/findings/V16__*.sql"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/annotation/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/annotation/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/explain/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/explain/**"
  - "modules/workflows/src/main/resources/db/workflows/V024__*.sql"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/annotation/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/annotation/**"
  - "modules/ai/src/main/resources/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/AnnotationWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/McpWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/**/GraphNote*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/**/Annotation*.java"
  - "contracts/mcp-tools.json"
  - "contracts/openapi.yaml"
  - "contracts/CHANGELOG.md"
sec: true
status: ready
---

**Goal:** phase 3a of `docs/design/code-refs-and-annotations.md` (§4, §9, REF-4), with the user's Decisions (Q4: graph notes on in full reviews, capped at 30). The agent writes notes on methods and calls ("when x is true"), and Explain's stage notes and citations become annotations.

**Read:**
- the design note §2 to §4 and §6 (Explain), and its Decisions
- REF-0's `core.annotation`, REF-1's providers and `AnnotationWiring`
- AI-9's explain job, `ExplainTools` and `submit_explanation`
- THR-3's ask scope
- the review's submit tools (`SubmitTools`)
- `contracts/mcp-tools.json`

**Deliver (each with a failing test first):**
- **`graph_note` storage** (findings V16): kind, target (symbol, or caller, callee and site line), side, note, text, provenance (job, run kind, commit), all bounded and append-only through `EventScopes.within`.
- **`submit_graph_note`** in review, ask and explain runs, exactly as §4 says:
  - the scope pins the commit
  - the server checks that the symbol exists, that the edge exists (call, dispatch or reference, with its confidence kept), and that a site line falls in the caller's span
  - a refused note comes back with a message the agent can act on
  - caps: 30 per review, 10 per ask, 200 per explain run
  - duplicates are dropped
  - declared in `mcp-tools.json` and named in each run's addendum

  Untrusted text stays bounded and kept as data.
- **Providers:** `graph-note` and `stage-note` (over AI-9's explanation storage), replacing REF-1's NOT_RUN entries. Both go stale with their head, or with the explanation's `outOfDate`.
- **`submit_explanation`:** gains an optional `edge` on a stage note, and structured `refs[]` cited as `[[n]]`. A ref that doesn't resolve in the PR's index at the head is dropped and counted (V024 for the stored refs). The change is additive, and the old shape still works.
- **Security, with fake-claude:**
  - injection can't create a note on another PR or commit, or exceed the caps
  - the tools never accept a sha
  - an invalid symbol or edge is refused

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership REF-4`.
