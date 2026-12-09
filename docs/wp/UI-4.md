---
id: UI-4
milestone: M3
depends: [UI-3, APP-4]
module: frontend
owns:
  - "frontend/src/features/code/**"
  - "frontend/src/routes/code*.tsx"
  - "frontend/src/routes/code/**"
  - "frontend/src/mocks/code.ts"
  - "frontend/e2e/code*.spec.ts"
sec: true
status: ready
---

**Goal:** code navigation in the UI (DESIGN §11.2 Symbol panel, §11.3): Monaco providers backed by the API, the context menu, the trail, a code screen and the symbol panel.

**Read:** DESIGN §11, `spikes/s2/REPORT.md`, `contracts/openapi.yaml` (`/api/code/*`), `frontend/src/features/diff` (UI-3's focused Monaco editor), `CLAUDE.md`.

**Deliver:** definition, hover, references and call hierarchy providers on the focused diff editor and a code screen, the §11.3 context menu with its shortcuts, the trail (back and forward), the symbol panel (signature, Javadoc, callers, callees, overrides, tests), not-indexed and truncated states shown plainly, "no callers found" with its reasons.

**Acceptance:** provider unit tests with MSW, a Playwright smoke (open a file, go to definition, find callers, back on the trail), no CSP violations.

**Checks:** `bin/check`, `bin/check-ownership UI-4`.
