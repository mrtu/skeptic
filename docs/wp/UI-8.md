---
id: UI-8
milestone: M4
depends: [FND-5, UI-3, FIX-23, UX-10]
module: frontend
owns:
  - "frontend/src/features/plan/**"
  - "frontend/src/routes/prs.$number.tsx"
  - "frontend/src/routes/-prs.$number.test.tsx"
  - "frontend/src/mocks/plan.ts"
sec: true
status: ready
---

**Goal:** the Plan panel of the PR workspace (DESIGN §11.2): review units in risk order with their signals, findings and hints, PR-wide signals, and the hints list, so the user reads the PR in the order the analysis suggests.

**UX round (UX §7):** waits for UX-10, since it shares `frontend/src` and edits `prs.$number.tsx`. Build on the tokens and the `src/ui` primitives, and put the Plan panel in the PR workspace's left pane above the tree.

**Read:** DESIGN §6.5, §6.6, §11.2, §11.4, IMPLEMENTATION §2-5 and §8, `frontend/README.md`, `contracts/openapi.yaml` (`/api/prs/{n}/units`, `Plan`, `ReviewUnit`, `Signal`, `/api/prs/{n}/hints`, `Hint`, `Finding`), `frontend/src/routes/prs.$number.tsx` and `features/diff` (the workspace and its sidebar), `CLAUDE.md`. FIX-23 owns `frontend/src/**` until it merges: start after it.

**Consumes (do not edit):** the contract and generated types, `features/diff`, `features/review`, `features/code`, `features/flags`.

**Before you start:** the coordinator registers an empty `src/mocks/plan.ts` in `src/mocks/handlers.ts`, and types `ReviewUnit.bundle` in the contract. If either is missing, ask.

**Deliver:**
- `features/plan`: a `PlanPanel` for the workspace sidebar, above Files and Findings: units by position with title, risk, symbols, paths and signal chips, expandable to the unit's signals (message, weight, `path:line` as a link into the diff) and its bundle summary (change kinds, entry points reached, tests).
- Finding badges on units (●B, ●W): `ReviewUnit` has no finding list, so match findings to a unit by primary anchor path and line within the unit's paths. Note it in your report so the contract can carry it later.
- PR-wide signals, and the user's pending decisions.
- A Hints section: hints by kind (intent, risk, question, use case, test gap) with their unit, jumping to the anchor, text as sanitised Markdown.
- States: no plan yet for this head ("analysis has not run" with the latest analyse job if any), a plan for an older head flagged as behind, a unit whose symbols are unavailable because the index was not ready.
- Mount it in `prs.$number.tsx` behind the `impact` feature flag. If UI-5 has merged, also mount its `FlowPanel` in the right-hand panel, focused on the selected unit's first symbol.
- Signal messages, titles and hint text are untrusted: text nodes or sanitised Markdown only.

**Acceptance:**
- Vitest with MSW: units in risk order, signal chips and expansion, finding badges by anchor, hints jump to their anchor, no-plan and behind states, flag off hides the panel.
- Hostile hint and signal text renders inert.

**Checks:** `bin/check`, `bin/check-ownership UI-8`.
