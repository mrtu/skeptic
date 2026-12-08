---
id: FIX-14
milestone: M2
depends: [APP-3, UI-3, UI-6, FIX-12]
module: app
owns:
  - "modules/app/**"
  - "contracts/openapi.yaml"
  - "frontend/**"
  - "ops/**"
  - "bin/skeptic"
sec: true
status: ready
---

**Goal:** the app and frontend findings of `docs/reviews/waveM2b-review-fable.md` (APP-3, W-1 and W-3 API side, N12-1 wiring) and the frontend follow-ups of `docs/reviews/waveM2a-review-fable.md` (UI-3, UI-6).

**Read:** both reviews, the APP-3, UI-3, UI-6 rows of `docs/WORK.md`, `contracts/openapi.yaml`, the frontend under `frontend/src`, the `app` README, `docs/wp/FIX-13.md` (runs in parallel, adds the linter probe and the resumable-review check), DESIGN §11, §13, §14, `spikes/s2/REPORT.md`, `CLAUDE.md`.

**Deliver (each with a failing test first):**
- **A-1:** the add, accept and edit forms use the skill's fields (title, Where, What, Failure, Rule). Then make them required in the contract and drop `body` and the boolean `accept`. Until a form is on the new fields, the API answers 400 to `body`.
- **W-1 (app side):** gate the edit and export endpoints and the UI on FIX-13's linter probe, with a clear message ("the linter does not accept a human pass yet: your skill needs the SKL-2 change"). If FIX-13 hasn't merged, write the gate against its brief and finish after rebasing.
- **W-3 (API side):** refuse an export while the PR has a resumable review, with a code.
- **N12-1 wiring:** pass the drafts sink to `RunDirectoryCleanup.Ports`, with a wiring test.
- **A-2:** a PR whose diff is over the cap still has a workspace (file list from `--numstat` or `--raw`, hunks per file), or at least a problem code the UI shows. **A-3, A-4.**
- **Frontend (M2a):** U3-1 ("Large diff not rendered" with `tooLarge`, unmount far files), U3-2 (Monaco out of the entry bundle), U3-3 (TypeScript, CSS and HTML workers), U3-5, U6-1 (act on `Problem.code`), U6-2 (one session-token path with one retry in the shared client), U6-3. X4-2: serve `replay-misses.jsonl` and `replay-repeats.jsonl` in the job detail and show them.

**Checks:** `CI=true ./gradlew :app:check`, `yarn lint`, `yarn prettier`, `yarn ts-lint`, Vitest and Playwright, `bin/check`, `bin/check-ownership FIX-14`.
