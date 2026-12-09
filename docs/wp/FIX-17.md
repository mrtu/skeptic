---
id: FIX-17
milestone: M2
depends: [FIX-16]
module: app
owns:
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/findings/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/edits/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/jobs/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/diff/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/MetaController.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ExportWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/**"
  - "contracts/openapi.yaml"
  - "frontend/src/features/edits/**"
  - "frontend/src/features/jobs/**"
  - "frontend/src/features/findings/**"
  - "frontend/src/mocks/edits.ts"
  - "frontend/src/mocks/jobs.ts"
  - "frontend/src/mocks/findings.ts"
sec: true
status: todo
---

**Goal:** the app and frontend findings of `docs/reviews/waveM2c-review-fable.md` (FIX-14 section, the app sides of F13-2, F13-4, F13-5, and X-2), wiring what FIX-16 exposes.

**Read:** that review, FIX-16's report and README changes, the FIX-14 brief, the `app` and `frontend` READMEs, DESIGN §11, §13, `CLAUDE.md`.

**Deliver (each with a failing test first):**
- **F13-2:** serve a PR's lapsed (closed) edits with reason and time, show them on the finding and in the edits bar, and carry the export outcome in a review job's `outcome`.
- **F13-4 (app side):** `GET /api/meta` and edit requests never wait on the probe. The gate's message carries the linter's rejection detail as untrusted text.
- **F13-5 (app side):** a `POST /api/jobs/{id}/dismiss` (session token) for a stopped review, a button on the Jobs screen and in the export bar's refusal, and advice text that can be followed.
- **F14-1:** in edit mode validate only the changed fields, and read fields written with `*` bullets.
- **F14-2:** never cache a `missing` fingerprint.
- **X-2:** the export operation's text says `NEEDS_ATTENTION` for the codes that end that way.

**Acceptance:** OpenAPI contract tests, Vitest for the UI changes, the coverage lists updated. `bin/check` green.

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership FIX-17`.
