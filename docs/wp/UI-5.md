---
id: UI-5
milestone: M4
depends: [FND-5, UI-4, FIX-23, UX-10]
module: frontend
owns:
  - "frontend/src/features/flow/**"
  - "frontend/src/routes/flow*.tsx"
  - "frontend/src/routes/-flow*.test.tsx"
  - "frontend/src/mocks/flow.ts"
  - "frontend/e2e/flow*.spec.ts"
  - "frontend/package.json"
  - "frontend/yarn.lock"
  - "frontend/src/mocks/handlers.ts"
  - "frontend/src/mocks/meta.ts"
  - "frontend/src/features/flags/useFeatures.test.tsx"
sec: true
status: ready
---

**Goal:** the Flow view (DESIGN §11.2): for a symbol at a PR head, the entry points that reach it, the path down to it, its callees and the call-graph change, laid out left to right with React Flow and ELK, with "Record this path" turning a path into an overlay flow proposal.

**UX round (UX §7):** waits for UX-10, since it shares `frontend/src`. Build on the tokens and the `src/ui` primitives, and put the Flow view in the PR workspace's right-pane tabs.

**Read:** DESIGN §9.4, §9.5, §10 (flow proposals), §11.2 (Flow), §11.4, IMPLEMENTATION §2-5 and §8, `frontend/README.md`, `contracts/openapi.yaml` (`/api/code/{sha}/entry-paths`, `callers`, `callees`, `graph-diff`, `CallSites.crossCutting`, `EntryPaths`, `/api/overlay/flow`, `NewFlow`, `ReviewUnit.bundle`), `frontend/src/features/code` (UI-4's API helpers, trail and not-indexed states to reuse), the GRF-2 brief (cross-cutting answers), `CLAUDE.md`. FIX-23 owns `frontend/src/**` until it merges: start after it.

**Consumes (do not edit):** `contracts/openapi.yaml` and the generated `src/api/schema.d.ts`, `features/code`, `features/review/markdown` (the sanitiser), `features/flags`.

**Before you start:** the coordinator registers an empty `src/mocks/flow.ts` in `src/mocks/handlers.ts`, and types `ReviewUnit.bundle` in the contract (change kinds per symbol). If either is missing, ask rather than editing those files.

**Coordinator grants:** add `elkjs` (an exact version at least two weeks old) and `@xyflow/react` if it needs a bump, to `frontend/package.json` and `yarn.lock`, nothing else there.

**Deliver:**
- `features/flow`: a pure model that builds nodes and edges from entry paths, callees, the graph diff, change kinds and findings, then an ELK layered layout (left to right), then React Flow rendering. ELK runs in a same-origin worker or synchronously from the bundle, never through `eval`, so the CSP holds.
- Styling: nodes coloured by change kind with finding badges, entry point nodes named by their display name, added edges green and removed edges red, `NAME` confidence edges dashed, "via" on dispatch edges, a badge on cross-cutting symbols with the count they wrap (and no traced paths below them).
- Expand: a node's callers or callees load on demand (`/callers?depth=1`, `/callees`, or `entry-paths` from that node), merged into the graph without moving what is already laid out more than ELK must.
- States said plainly: not indexed, indexing, failed, truncated, "only `MAIN` entry points recorded" (`coverageNotes`), no paths with `emptyReasons`. Never an empty canvas without a reason.
- "Record this path": pick a path, edit the title (the overlay question) and step notes (200 characters each), choose the module (prefilled from the path, editable), then `POST /api/overlay/flow`. Show the server's validation errors as text.
- `FlowPanel` exported from `features/flow/index.ts` for the PR workspace's right-hand panel, and a standalone route `/flow/$sha` (`symbol`, `base`, `pr` in the search) for links and the smoke. Mounting the panel in the PR workspace is a follow-up for the coordinator or UI-8. Behind the `impact` feature flag.
- Symbol ids, notes and display names are untrusted: text nodes only.

**Acceptance:**
- Layout unit tests: a fixed graph gives a stable left-to-right order, expand adds nodes without reordering existing ranks, added and removed edges and dashed name edges get their styles, a cross-cutting node shows its count.
- Model tests for every empty and not-ready state.
- "Record this path" sends the `NewFlow` the contract expects (Vitest with MSW) and shows a 400's errors.
- Playwright smoke on the mock: open `/flow/<sha>?symbol=...`, see the entry points, expand a node, record a path, with no CSP violations.

**Checks:** `bin/check`, `bin/check-ownership UI-5`.
