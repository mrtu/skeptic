---
id: REF-5
milestone: REF
depends: [REF-3, REF-4]
module: frontend
owns:
  - "frontend/src/features/flow/**"
  - "frontend/src/features/code/**"
  - "frontend/src/features/history/**"
  - "frontend/src/features/annotations/**"
  - "frontend/src/mocks/annotations.ts"
  - "frontend/src/mocks/annotations.test.ts"
  - "frontend/e2e/flow*.spec.ts"
  - "frontend/e2e/code*.spec.ts"
  - "frontend/e2e/history*.spec.ts"
  - "frontend/e2e/graph-notes*.spec.ts"
sec: false
status: ready
---

**Goal:** phase 3b of `docs/design/code-refs-and-annotations.md` (§9, REF-5), apart from the Explain screen, which is UI-9. Annotations, graph notes above all, appear on the remaining surfaces.

**Deliver (each with a failing test first):**
- **Flow view (`features/flow`):** annotation chips on nodes and labels on edges from REF-3's registry (graph notes on calls such as "when x is true", stage notes, findings by severity), using UI-5's selection and `reveal`.
- **Code screen (`features/code`):** with `?pr=` context, the same zones and gutter marks for that PR's annotations on the file at its commit, one path. Unchanged files show their notes too.
- **Timeline and Activity (`features/history`):** rows for graph notes and stage notes by kind, each with `<CodeRefLink>`.
- **User-written graph notes (Q6):** "Add a note" on a method or a call in the diff, code screen and Flow view. Build it against the mock, and report the backend endpoint it needs, which a later package adds (the design note names it).

**Read:** the design note in full with its Decisions, REF-3's registry, UI-5's `FlowPanel`, the code screen, `features/history`, and REF-4's annotation kinds.

**Parallel:** UI-9 runs in parallel on `features/explain` and the PR route. Never edit those. Mock changes stay in `mocks/annotations.ts`.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership REF-5`.
