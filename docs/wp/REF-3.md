---
id: REF-3
milestone: REF
depends: [REF-1, REF-2, UX-14, FIX-35]
module: frontend
owns:
  - "frontend/src/features/annotations/**"
  - "frontend/src/features/diff/**"
  - "frontend/src/features/workspace/**"
  - "frontend/src/features/tree/**"
  - "frontend/src/mocks/annotations.ts"
  - "frontend/src/mocks/annotations.test.ts"
  - "frontend/e2e/annotations*.spec.ts"
  - "frontend/e2e/bundle.spec.ts"
sec: false
status: ready
---

**Goal:** phase 2b of `docs/design/code-refs-and-annotations.md` (§9, REF-3). One annotation layer in the diff, fed by `/api/prs/{n}/annotations` (REF-1) and rendered by kind through a registry.

**Read:**
- the design note in full, with its Decisions:
  - Q3: stale findings sit at their re-mapped lines with a "moved" label, and lost ones above the file
  - Q7: signals and overlay notes show as gutter marks by default, and as zones through the filter
- REF-1's API in `contracts/openapi.yaml` (states, `inDiff`, batch status, `ETag`)
- REF-2's `features/refs` (`<CodeRefLink>`, the resolver)
- UX-14's `features/diff/highlight` and `LightDiff`
- FIX-35's reveal in `DiffWorkspace`
- `ZoneItem` and `targetsForPath`, which this replaces
- `docs/UX.md`

**Deliver (each with a failing test first):**
- **Registry:** `features/annotations`, the kind registry with one renderer per surface: diff zone, gutter mark, file-tree badge and list row. It has a generic fallback for unknown kinds.
- **Data:** one query per PR head with `If-None-Match`, and the page's batch status shown: a source that is OFF, NOT_RUN or FAILED is said plainly, never shown as "none".
- **Diff:** zones and gutter marks from annotations in `LightDiff` and `FocusedDiff`, replacing `ZoneItem` and `targetsForPath`. Stale states are shown per Q3. Syntax colouring, the reveal and selection keep working. UX-14's "too large" note moves into the file header.
- **File tree:** badges by kind and severity.
- **Filter:** one control (kinds and sources) kept in the URL, with Q7's defaults.
- **Edits:** finding edits, threads, proposals and the draft stay kind-specific, reached from the zone.

**Acceptance:**
- Vitest for the registry, each renderer, the states and the filter. Hostile titles render as text.
- Playwright on the 40-file mock in both themes: zones and gutter marks, a moved and a lost finding, the filter in the URL, zero CSP violations, and the workspace budget unchanged.
- Screenshots.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership REF-3`.
