---
id: FIX-38
milestone: REF
depends: [REF-4]
module: app, ai, workflows
owns:
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/AskWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ExplainWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/AnnotationWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/McpWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/config/SkepticProperties.java"
  - "modules/app/src/main/resources/application.yaml"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/explain/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/**"
  - "modules/ai/src/main/java/dev/joao/skeptic/ai/**/RunDirectories*.java"
  - "modules/ai/src/main/resources/**"
  - "modules/ai/src/test/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/annotation/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/annotation/**"
  - "fixtures/**"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/ask/AskToolsTest.java"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/explain/ExplainToolsTest.java"
sec: true
status: ready
---

**Goal:** finish REF-4's wiring, so graph notes work in the running app as the user decided (Q4: on in full reviews, capped at 30).

**Deliver (each with a test that fails without it):**
- **Reviews:** `skeptic.features.graph-notes` defaults to on, and the review serves `submit_graph_note`. Update `ReviewWiringTest`'s tool count and fake-claude's `system/init` expectations to match.
- **Asks and explanations:** `AskWiring` and `ExplainWiring` pass the `graphNoteSink`, so both runs are served the tool. `RunDirectories` and the start-up assertions expect it. The ask addendum names it, with its golden test updated.
- **Explain API:** `ExplanationJson` serves `refs`, `refsDropped` and each stage note's `edge`, as the contract already allows.
- **FIX-37's shims:** switch `AnnotationWiring` and `FortyFilePr` to `new ThreadAnnotations(snapshots)`, and delete the two compatibility shims.

**Read:** REF-4's notes in `docs/WORK.md`, `docs/design/code-refs-and-annotations.md` §4 and §6 and its Decisions, and the app's ask and explain wiring.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership FIX-38`.
