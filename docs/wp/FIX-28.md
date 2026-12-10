---
id: FIX-28
milestone: UX
depends: [UX-10, FIX-27]
module: frontend
owns:
  - "frontend/src/**"
  - "frontend/e2e/**"
  - "frontend/README.md"
sec: true
status: ready
---

**Goal:** the frontend findings of `docs/reviews/waveUXb-review-fable.md` (sections UX-10, UX-7, UX-8, UX-9, CO-7, and the frontend smaller items and drift).

**Read:** that review, the UX-7 to UX-10 briefs, `docs/UX.md` §1, §4, §5, `frontend/README.md`, DESIGN §11, §11.4, `CLAUDE.md`. FIX-29 (app and workflows) and FIX-30 (analyse, overlay) run in parallel. FIX-29 adds run counts to `JobDetail` and fixes `lastRun`: use them when they land, and handle their absence meanwhile.

**Deliver (each with a failing test first):**
- **U10-1 (high):** the pre-post check takes its structure from the same mdast the preview builds: `code`, `inlineCode`, `html`, `link`, `image`, `definition` nodes, with the mention and URL rules on text nodes only. Every scenario in the review (escaped backticks, backticks across list items, headings and table cells, an unclosed fence in a list item) becomes a test that flags.
- **U10-2:** `\p{Cf}`, tag characters, variation selectors, U+206A to U+206F and the fillers are flagged and shown in the editor and preview. Character references are decoded before the rules, and bidi is revealed on text nodes after parsing.
- **U10-3:** a mention after any non-alphanumeric, and every `<` followed by a letter, `/`, `!` or `?` outside code, are flagged.
- **U10-4 to U10-7:** references resolved and hosts looked for anywhere in a link's label, the "Copy all as one" text checked as copied, Move disabled while the draft is dirty, a failed save with no problem body says so.
- **UX §1.5:** a comment made from a finding with one click keeps the agent's mark until edited.
- **U7-1 (medium):** the queue keeps its selection by PR number. **U7-2 (medium):** a finished run's header counts the whole run (from FIX-29's `JobDetail` counts, or by reading the stream once). **U7-3 (medium):** the review dialog and the trace read `Meta.reviewModels`, `reviewEfforts` and `reviewBudgetUsd`. **U7-4, U7-7** and the running row's turns and cost.
- **U8-1 (medium):** a jump to a far file lands on it (scroll again until layout settles). **U8-2 to U8-5**, Enter on a nested Try again, the `e` shortcut.
- **U9-1 (medium):** `RereviewPage` keyed by PR. **U9-2 (UI side):** the Agent tab and the review dialog use the newest REVIEW or CARRY_FORWARD run. **U9-3 to U9-6.**
- **CO-7:** every spec that asserts CSP collects violations in Node (`theme.spec.ts`'s collector) with no retries, and the running job's live trace is checked.
- **X-4:** the mocks send only what the real app sends (permission denials, counts, failsLint), so tests can't pass on mock-only data.
- **Drift:** `frontend/README.md` names the workspace, rereview and draft features.

**Acceptance:** each item has a test that fails without the fix. Vitest and Playwright green, zero CSP violations in both themes. `bin/build-slot bin/check` green.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership FIX-28`.
