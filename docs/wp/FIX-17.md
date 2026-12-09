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
  - "modules/app/src/test/resources/api/*.txt"
  - "frontend/src/features/edits/**"
  - "frontend/src/features/jobs/**"
  - "frontend/src/features/findings/**"
  - "frontend/src/mocks/edits.ts"
  - "frontend/src/mocks/jobs.ts"
  - "frontend/src/mocks/findings.ts"
  - "frontend/src/mocks/handlers.ts"
  - "frontend/src/mocks/code.ts"
  - "frontend/src/features/diff/components/FocusedDiff.tsx"
  - "frontend/src/features/diff/components/FocusedDiff.test.tsx"
  - "frontend/src/features/diff/**"
  - "frontend/src/features/review/**"
  - "frontend/src/routes/prs.$number.tsx"
  - "frontend/src/routes/code.$sha.$.tsx"
  - "frontend/e2e/**"
sec: true
status: ready
---

**Goal:** the app and frontend findings of `docs/reviews/waveM2c-review-fable.md` (FIX-14 section, the app sides of F13-2, F13-4, F13-5, and X-2), wiring what FIX-16 exposes.

**Read:** that review, FIX-16's report and README changes, the FIX-14 brief, the `app` and `frontend` READMEs, DESIGN §11, §13, `CLAUDE.md`.

**Deliver (each with a failing test first):**
- **F13-2:** serve a PR's lapsed (closed) edits with reason and time, show them on the finding and in the edits bar, and carry the export outcome in a review job's `outcome`.
- **F13-4 (app side):** `GET /api/meta` and edit requests never wait on the probe. The gate's message carries the linter's rejection detail as untrusted text.
- **F13-5 (app side):** a `POST /api/jobs/{id}/dismiss` (session token) for a stopped review, a button on the Jobs screen and in the export bar's refusal, and advice text that can be followed.
- **F14-1:** in edit mode validate only the changed fields, and read fields written with `*` bullets.
- **F14-2:** never cache a `missing` fingerprint.
- **UI-4 wiring (M3):** add `codeHandlers` to `mocks/handlers.ts` and drop the route loader's mock workaround. `FocusedDiff` calls `loadDiffNavigation()` then `attachDiffNavigation(editor, {head, mergeBase, path, basePath, onNavigate})` in `onMount`, `onNavigate` linking to `codeHref(...)`. Mount the trail bar and symbol panel in the PR workspace sidebar (DESIGN §11.2). "Add finding here" gets the workspace's add-finding handler. A Playwright step: F12 in the PR diff lands on the code screen.
- **X-2:** the export operation's text says `NEEDS_ATTENTION` for the codes that end that way.

**FIX-16 exposed (wire all of it):**
- `PendingEdits.closed(pr)` and `closed(key)` return `ClosedEdit(edit, state, closedBy, closedAt, exportedBy, reason)`, newest first. Serve and show them, with `lapsed()` and `reason`.
- `FindingsModule.linterProbe(lint, skillDir, clock, executor)` replaces the bean in `FindingsApiConfig`, on a background executor. `humanPass()` never blocks, the jobs use `humanPass(Duration)`. Show `HumanPass.errors()` or `detail()` instead of the fixed SKL-2 sentence. Then remove the old `linterProbe(lint, script)` call.
- `ReviewWiring`: `handler.markInterruptedRuns(queue::settle)` instead of `markInterruptedRuns()`.
- `JobQueue.dismiss(id, reason)` (false when the job is not stopped or is running) behind the dismiss endpoint and button. The refusal text says "resume, start a new review, or dismiss it".
- New reason code `REVIEW_FILE_CHANGED` (FAILED), events `dismissed`, `settled`, `review-superseded`, job error prefix `DISMISSED:`. Add them to the contract and the UI's labels.
- `JobQueue.dismiss` and `settle` are default methods that throw: override them in the app's fakes that get called.

**FIX-18 leftovers:**
- Test `CodeWiring.compileErrors(store)` with a path (in `app/wiring` tests), and move `McpNavigationWiringTest` and `CodeWiringTest` onto `core.code.CompileErrorSource`.
- The Playwright run logs `500` from the mock `/api/code/{sha}/definition` (for example `ExperimentService.java` line 16 col 17). Find why the mock answers 500, fix it, and make the smoke fail on any unexpected 5xx.

**Acceptance:** OpenAPI contract tests, Vitest for the UI changes, the coverage lists updated. `bin/check` green.

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership FIX-17`.
