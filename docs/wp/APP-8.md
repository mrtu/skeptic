---
id: APP-8
milestone: M4
depends: [WF-5]
module: app
owns:
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/units/**"
  - "modules/app/src/test/resources/api/*.txt"
  - "contracts/openapi.yaml"
  - "contracts/CHANGELOG.md"
  - "frontend/src/mocks/plan.ts"
sec: false
status: ready
---

**Goal:** serve the stored plan to the UI. This is the `/api/prs/{n}/units` part of APP-7, split out so the Plan panel (UI-8) shows real data before the overlay endpoints exist. APP-7 keeps the overlay endpoints, `Symbol.overlay` and the poller.

**Read:** `CLAUDE.md`, APP-7's brief (the units bullet and its acceptance), the WF-5 notes in `docs/WORK.md` (`StoredPlans.analysed(pr, head)` and `latest(pr)`, `AnalysedPlan.symbolsKnown(unit)`, `filesWithoutSymbols`, and serialising ids, paths and SHAs as plain strings, as ANA-2's golden serialiser does), the `analyse` and `workflows` READMEs, `contracts/openapi.yaml` (`Plan`, `ReviewUnit`, `UnitBundle`, `Story`), and UI-8's `frontend/src/features/plan` with `mocks/plan.ts`, which shows what the UI expects.

**Deliver (each with a failing test first):**
- `GET /api/prs/{n}/units?head=`: the plan for the head (default: the latest synced head).
- When that head has no plan but an older head does, serve the older plan with its own `head`, so the UI shows its "behind" bar.
- No plan at all is a 404 with problem code `PLAN_NOT_FOUND` and the latest ANALYSE job's id, status and error, when there is one.
- An unknown PR is a 404 `PR_NOT_SYNCED`.
- Each `ReviewUnit` gains `findings`, the keys of the open findings whose primary anchor falls in the unit's symbols or hunks at the plan's head, joined at serve time, never stored. It also gains `symbolsKnown`, a boolean from `AnalysedPlan`. Both are additive in `openapi.yaml`, with a CHANGELOG row (newest first: Date | WP | File | Change | Breaks).
- Update `frontend/src/mocks/plan.ts` to send the two new fields and the 404 problem exactly as the app does. UI-8 may then drop its anchor matching and note-text detection: report this, don't edit `features/plan`.
- Move the operation from `pending-operations.txt` to `implemented-operations.txt`. Every response is validated against the contract.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership APP-8`.
