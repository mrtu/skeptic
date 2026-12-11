---
id: REF-2
milestone: REF
depends: [REF-0]
module: frontend
owns:
  - "frontend/src/features/refs/**"
  - "frontend/src/features/review/components/FindingPanel.tsx"
  - "frontend/src/features/review/components/FindingPanel.test.tsx"
  - "frontend/src/features/thread/**"
  - "frontend/src/features/history/**"
  - "frontend/src/features/plan/**"
  - "frontend/src/features/flow/**"
  - "frontend/src/features/draft/**"
  - "frontend/src/features/rereview/**"
  - "frontend/src/features/edits/**"
  - "frontend/src/features/workspace/search.ts"
  - "frontend/src/features/workspace/search.test.ts"
  - "frontend/src/features/workspace/PrWorkspace.tsx"
  - "frontend/src/features/workspace/PrWorkspace.test.tsx"
  - "frontend/src/features/workspace/components/FindingsPane.tsx"
  - "frontend/src/features/code/**"
  - "frontend/e2e/refs*.spec.ts"
  - "frontend/src/features/workspace/jump.ts"
  - "frontend/src/features/workspace/index.ts"
sec: false
status: ready
---

**Goal:** phase 2a of `docs/design/code-refs-and-annotations.md` (§9, REF-2). One code locator and one click behaviour for every rendered reference. This absorbs FIX-36, so a finding's Flow steps become clickable, which the user asked for on PR 18381.

**Read:**
- the design note in full, with the user's Decisions: Q2, an unchanged file opens in the centre pane, ⌘-click or "Open in code screen" opens the code screen. Q3, stale refs show at their re-mapped lines with a "moved" label.
- `contracts/code-ref-vectors.json`
- REF-0's `frontend/src/mocks/annotations.ts`, which has a reference encoder
- `docs/wp/FIX-36.md`
- the five current click paths and six label functions the note's inventory lists (`onAnchor`, `WorkspaceJump.toLines`, the thread's fake anchor, the trail, `CallTree.onSymbol`)

**Deliver (each with a failing test first):**
- **`features/refs`:**
  - the TypeScript `CodeRef` with parse and format, passing every vector in `code-ref-vectors.json` (valid, invalid and unbuildable)
  - `useCodeRefResolver`
  - `<CodeRefLink>`: a real `<a>` with the ref in its `href` (`?ref=`), a label from one formatter, a "moved" or "stale" state, and a keyboard path
  - `ref` in `WorkspaceSearch`, so a link reopens the same place
- **Resolution:**
  - in the PR's diff: reveal it there, using FIX-35's reveal by lines
  - in an unchanged file: open it in the centre pane, or the code screen on ⌘-click or "Open in code screen"
  - symbol-only: open the definition through `/api/code/{sha}/symbol`, mocked until REF-1
  - stale: re-mapped, and labelled
- **Applied to every rendered reference:** anchors, **flow steps**, hints, signals, threads, draft comments, proposal evidence, timeline anchors, overlay notes, call sites and story nodes. The five click paths and six label functions are removed.
- **e2e, in both themes:**
  - clicking a flow step in a changed file lands on its lines in the diff
  - one in an unchanged file opens it in the centre pane
  - a symbol-only ref opens its definition
  - a copied link reopens the same place
  - zero CSP violations

**Parallel:** REF-1 (backend) runs in parallel. UX-14 may still be merging in `features/diff` (`LightDiff`, highlight), so don't edit `features/diff`. If you need a hook there, report it.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership REF-2`.
