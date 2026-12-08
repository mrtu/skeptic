---
id: APP-3
milestone: M2
depends: [FIN-1, FIN-2, GIT-2, UI-3, UI-6]
module: app
owns:
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/findings/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/diff/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/code/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/prs/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/**"
  - "modules/app/src/test/resources/api/**"
  - "contracts/openapi.yaml"
  - "frontend/src/routes/prs.$number.tsx"
  - "frontend/src/mocks/handlers.ts"
  - "frontend/src/api/schema.d.ts"
sec: true
status: ready
---

**Goal:** the PR workspace endpoints, so the diff (UI-3) and edits (UI-6) work against the real app, and the UI wired together on the PR page.

**Read:** DESIGN §11, §12, §13, §14, `contracts/openapi.yaml`, the UI-3 and UI-6 rows and reports in `docs/WORK.md` (their requests to APP-3: hunk starts as git prints them, `PUT /viewed`, `/api/code/{sha}/file` at merge-base and head, a 409 on export with lint errors, a read-only flag, real `PendingEdit.payload` fields), `docs/wp/FIN-3.md` (runs in parallel), the READMEs of `app`, `findings`, `git`, `frontend/src/features/diff` and `features/edits`, `CLAUDE.md`.

**Coordination:** FIN-3 builds pending edits and the exporter in parallel. Serve the read endpoints first. For edits and export, code against FIN-3's public API once `git log origin/master` shows `FIN-3:`; until then keep those endpoints to the contract with a clear 501 and say so in your report.

**Deliver:**
- `GET /api/prs/{n}/files`, `/diff` (from `DiffSource`, hunk starts as git prints them), `/findings` (with anchors, status, pending edits), `/hints`, `/threads` (from the snapshot), `/review-file` (rendered input for the sanitiser, plus a read-only flag and lint errors), `PUT /api/prs/{n}/viewed`, `GET /api/code/{sha}/file` (only for the PR's merge-base, head and base tip: refuse any other SHA), `PATCH /api/findings/{key}` and the add and export endpoints (after FIN-3).
- Contract changes: a 409 with lint errors on export, the read-only flag, real `PendingEdit.payload` fields, anything UI-3 and UI-6 found missing. Regenerate `frontend/src/api/schema.d.ts`.
- Frontend wiring: add `diffHandlers` to `mocks/handlers.ts` and drop UI-3's `installDiffMocks`, render UI-6's `PendingEditsBar`, `FindingActions` and `AddFindingForm` on the PR page.

**Acceptance:**
- OpenAPI contract test for every new operation, the coverage lists updated.
- `/api/code/{sha}/file` refuses a SHA outside the PR's pinned commits and a path outside the repository.
- A wiring test: a fixture PR synced through the app shows its findings anchored in `/diff` order.
- Frontend: `yarn lint`, `yarn prettier`, `yarn ts-lint`, Vitest and Playwright pass with the real wiring.

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership APP-3`.
