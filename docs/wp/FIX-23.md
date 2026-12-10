---
id: FIX-23
milestone: M3
depends: [FIX-22]
module: frontend
owns:
  - "frontend/src/**"
  - "frontend/e2e/**"
sec: true
status: ready
---

**Goal:** the frontend findings of `docs/reviews/waveM3b-review-fable.md`.

**Read:** that review, FIX-22's report, `frontend/README.md`, DESIGN §11, `CLAUDE.md`.

**Deliver (each with a failing test first):**
- **NX-1 (medium, screen):** the code screen renders from `data` whenever it has any, a failed refetch shows a notice over the file rather than replacing it, a busy answer says busy with Try again, and the file's index state may be absent or unknown.
- **N21-1:** the definition and peek actions have their own menu entries, Monaco's own "Go to Definition" and "Peek" entries are removed, and shortcut labels match.
- **N21-2:** a change of the file's index state invalidates the commit's `['code', ...]` queries.
- **N21-3:** coverage notes shown once, and the default mock is a `MAIN`-only index as the app is before IDX-2.
- **N21-6:** the meta poll backs off towards a minute while the linter cannot be checked.
- **N21-8:** "View the file" navigates through the router with a trail entry, and F12 from the diff carries the merge-base as `base`.
- **NX-3 (UI):** "Index again" on cancelled index jobs and on the code screen's failed state.
- **N20-4 (UI):** send the start of the word at the caret.
- **From the first look at the installed app (2026-12-10, real data):**
  - The queue's Findings column shows "-" for PRs that have findings (18315 has 7). Find where the count should come from (API field or a missing join) and show it, with a test on the app's real shape.
  - GitHub thread bodies show raw markup (a bot's `<!-- ... --><picture><img ...>` appears as text). Render them through `SafeMarkdown` as DESIGN §11.4 allows (no raw HTML, no remote images, comments dropped), never as HTML.
  - The sidebar's findings list runs status and id together ("OPEN 18315-W1FILE"): separate them.
  - If a fix needs an app API change, report it rather than editing `modules/app`.
- **Smaller:** F12 asks `/definition` once. A busy call hierarchy level has Try again. Labels updated for FIX-22's renamed job code.

**FIX-22 changed (render all of it):**
- `IndexState.state` can be `UNKNOWN` on `SourceFile.index` when the index is busy, and `/file` no longer answers 503: keep the file on screen and ask again.
- The job error for a second index is now `INDEX_RUNNING` (was `INDEX_BUSY`): update `features/jobs/labels.ts` and its tests.
- `POST /api/jobs` for INDEX may answer 400 `INDEX_NOT_PINNED` or 409 `INDEX_QUEUE_FULL`, params are `{reindex}`: "Index again" handles both answers.
- A cancelled or interrupted index is retried by the next sync or nightly, its run shows `FAILED` with error `cancelled` or `interrupted`: offer "Index again" on it too.
- Searches, paths and diffs may come back `truncated` after 20 s: the existing truncated notices cover it, check the wording does not say "limit" only.
- `definition`, `hover` and `target` resolve a caret just after a name, so N20-4's UI part may be moot: check, and drop it if so.

**Acceptance:** each item has a test that fails without the fix. Vitest and Playwright green. `bin/check` green.

**Checks:** `bin/check`, `bin/check-ownership FIX-23`.
