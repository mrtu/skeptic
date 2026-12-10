---
id: UX-9
milestone: UX
depends: [UX-7, UX-8, UX-1, UX-2]
module: frontend
owns:
  - "frontend/src/features/rereview/**"
  - "frontend/src/routes/prs.$number.tsx"
  - "frontend/src/routes/-prs.$number.test.tsx"
  - "frontend/src/mocks/rereview.ts"
  - "frontend/e2e/rereview*.spec.ts"
  - "frontend/src/ui/**"
  - "frontend/src/features/code/**"
  - "frontend/src/features/review/markdown/**"
  - "frontend/e2e/bundle.spec.ts"
sec: true
status: ready
---

**Goal:** re-reviews on the PR page (UX §1.4, §3, §4, R1-R4, P4): the freshness bar, the "Since the last review" panel next to what the previous review said, re-review and carry forward from the PR page, and the Agent tab that shows the running or last review live. Commit subjects, finding text and trace text are untrusted, so it is security-sensitive.

**Read:** `docs/UX.md` §1.4, §3 and §4, DESIGN §7.8, §11.4, IMPLEMENTATION §2-5 and §8, `frontend/README.md`, `contracts/openapi.yaml` (`ReviewStatus`, `/api/prs/{n}/since`, `SinceLastReview`, `/api/prs/{n}/reviews`, `JobEvent.detail`), UX-7's exported `StartReviewDialog`, `CarryForwardDialog` and `LiveTrace`, UX-8's workspace state, header actions slot and right-pane tabs, `CLAUDE.md`.

**Consumes (do not edit):** `src/ui`, `features/jobs`, `features/workspace`, `features/diff`, `features/review`, the contract and generated types.

**Deliver:**
- **From FIX-24 and FIX-25 (use them):** `ReviewStatus.next` with `resumeJob` and `failsLint` (`VIEW` means resume or dismiss the stopped review, or fix the lint, so say which and offer it), the carry outcome `ALREADY_CARRIED` and the `export-outcome` event inside carry jobs, live `tokensOut` and cost that grow across repair and resume and a `turn` that continues the job's count, trace targets that may read `[redacted]`, `(run)` or `~`, and step details from `GET /api/jobs/{id}/trace` (each line's `text` is rebuilt JSON in the shape `traceSlice.ts` parses). FIX-27 runs in parallel and may add per-list completeness to `/since`: show "not read" where the API says so once it lands.
- **From the wave UXa review (frontend lows):** F23-1 to F23-4 and UX6-1 to UX6-10 in `docs/reviews/waveUXa-review-fable.md` (UX6-1, the first Escape closes a Dialog, first), and update `e2e/bundle.spec.ts`'s selector for the new tree (UX-8 report). These touch `frontend/src/ui/**`, `features/code/**`, `features/review/markdown/**` and `e2e/bundle.spec.ts`, which this package now owns.
- **Freshness bar** under the header when the review is not current: "3 new commits since the review at `a1b2c3d`" (stale), "Rebased onto master, same changes" (rebased), "Can't tell what changed: sync again" (unknown), with the matching primary action and "What changed". Hidden when current.
- **Header actions:** Re-review (opens `StartReviewDialog`, `r`), Carry forward when `next` says so, View when running.
- **"Since the last review" panel** (R3), a right-pane tab: on the left the previous review (verdict, findings with their dispositions and the Skeptic mark), on the right what changed (`/since`: rebase verdict, commits as `Sha` links with subjects as text, files with counts linking into the diff), and each prior finding's anchor state as a chip (unchanged, code changed, moved, lost).
- **Agent tab:** `LiveTrace` for the running review or carry forward, else the last review job, with a link to its job page. Submissions link to the finding in the Findings tab.
- **Re-run states:** while a review runs, the current findings and verdict stay visible, dimmed and labelled "previous run", until the job ends and the queries are refreshed. Finding zones of a stale review say "at `a1b2c3d`".
- **History:** the review history list (`/reviews`) at the bottom of the panel, with the context of each run as plain text.
- Mount everything in `prs.$number.tsx` through UX-8's slots and tabs.

**Acceptance:**
- Vitest with MSW: the bar and primary action for each freshness state, the since panel from a fixture (commits, files, anchor states), a 404 from `/since` on a first review says "no previous review", the Agent tab follows a running job and falls back to the last one, the dimmed previous run is replaced when the job ends, carry forward from the PR page.
- Hostile commit subjects, finding titles and trace targets render inert.
- Playwright on the production build in both themes: a stale PR, open "What changed", start a re-review with context, watch the Agent tab advance on the mock SSE, no CSP violations.

**Checks:** `bin/check`, `cd frontend && yarn e2e`, `bin/check-ownership UX-9`.

**Report:** what was built, deviations, contract change requests, follow-ups.
