---
id: FIX-21
milestone: M3
depends: [FIX-20, FIX-19]
module: frontend
owns:
  - "frontend/src/**"
  - "frontend/e2e/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/findings/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/edits/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/jobs/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/diff/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/MetaController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/HumanPassGate*.java"
  - "modules/app/src/test/resources/api/*.txt"
  - "modules/findings/README.md"
  - "contracts/openapi.yaml"
sec: true
status: ready
---

**Goal:** the frontend and app API findings of `docs/reviews/waveM3-review-fable.md` (UI-4 and FIX-17 sections, the UI side of UI4-1).

**Read:** that review, FIX-20's report (the file's index state), the UI-4 and FIX-17 briefs, `frontend/README.md`, DESIGN §11, `CLAUDE.md`.

**Deliver (each with a failing test first):**
- **UI4-1 (medium, UI side):** the code screen renders the file's `IndexState` from the real API shape (not a mock-only field), with no `staleTime: Infinity` on it. The mock sends what the app sends.
- **UI4-2 (medium):** Monaco's references and implementation peeks show when the answer was cut, beyond 20 files, not ready or failed (route them to the panel, or a notice), and F12 on a not-indexed commit says so instead of "No definition found".
- **UI4-3:** reveal on every navigation, even to the same URL.
- **UI4-4:** the trail from the PR page keeps the PR page, a trail click pushes rather than replaces, and the PR page's symbol panel waits for the cursor to rest (250 ms, as the code screen).
- **UI4-5:** "Compare with base" is reachable (a link with `?base=`), and a 404 at base reads as "not at base" without claiming why.
- **F17-1:** meta is refetched while it says probing.
- **F17-2:** the refusal carries the job id as a field, the bar dismisses that id and invalidates findings.
- **F17-3:** closed edits limited in SQL, a `lapsed=true` filter for the bar, `closedAt` rendered.
- **F17-4:** a resumed review's outcome still names its export.
- **F14-2 residue:** `setViewed` refuses (or retries) rather than store `head:missing`.
- **Smaller:** cap the linter text in the gate message, remove the last old `linterProbe(lint, script)` call in `HumanPassGateWiringTest`, fix the `findings` README line. A page-level test mounting the PR route with `TrailBar`, `SymbolPanel` and the add-finding handler. The mock's constructor ids use `#Type(...)` as the index does. `server-errors.ts` in every Playwright spec.

**FIX-20 added (render all of it):**
- `SourceFile.index` (an `IndexState`): the code screen's not-indexed notice comes from it. `indexed` is deprecated.
- `IndexState.skippedUnits`: when above 0, flag a non-empty list as possibly incomplete.
- `EntryPaths.entryPointKinds`, `testsFrom` (`ENTRY_POINTS` or `TEST_ANNOTATIONS`) and `coverageNotes`: show them with the paths and in the Tests section.
- A 503 with code `INDEX_BUSY` (and `Retry-After`) on any code endpoint: "the index is busy, try again", never an empty result, in the panel and in Monaco's widgets.
- Definition, hover and references are empty for a position inside a body that is not on a name: say "no symbol here" rather than nothing.
- FIX-19: index jobs end `FAILED: INDEX_BUSY` and never emit `index-waiting`, and a failed commit is indexed again only on request. Add the label, and a reindex action if the jobs screen has a natural place for it.

**Acceptance:** each item has a test that fails without the fix. Vitest, Playwright and the API contract tests green. `bin/check` green.

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership FIX-21`.
