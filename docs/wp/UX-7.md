---
id: UX-7
milestone: UX
depends: [UX-6, UX-3, UX-4]
module: frontend
owns:
  - "frontend/src/features/jobs/**"
  - "frontend/src/routes/index.tsx"
  - "frontend/src/routes/jobs.tsx"
  - "frontend/src/routes/jobs.$id.tsx"
  - "frontend/src/routes/-index*.test.tsx"
  - "frontend/src/routes/-jobs*.test.tsx"
  - "frontend/src/mocks/jobs.ts"
  - "frontend/src/mocks/prs.ts"
  - "frontend/e2e/queue*.spec.ts"
  - "frontend/e2e/jobs*.spec.ts"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/prs/PrsController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/prs/PrsApiTest.java"
  - "frontend/src/styles/legacy.css"
sec: true
status: ready
---

**Goal:** the queue and jobs screens in the new design (UX §1.1 Queue and Jobs, §1.4, §3.2, §4, P1, P4, P6, P7, P8, P10), the review dialog with model, effort and context (R4), the carry-forward action, and the live trace component the PR page reuses. Trace and PR text is untrusted, so it is security-sensitive.

**Read:** `docs/UX.md` §1, §3, §4 and §6, DESIGN §7.6, §11.1, §11.4, IMPLEMENTATION §2-5 and §8, `frontend/README.md` (with UX-6's token and `src/ui` sections), `contracts/openapi.yaml` (`PrSummary.review`, `ReviewStatus`, `ReviewRun`, `/api/prs/{n}/reviews`, `Job`, `JobEvent.detail`, `TraceStep`, `NewJob`, `JobType.CARRY_FORWARD`, `Meta.githubUrl`), `features/jobs` today (SSE handling fixed in UI-1: keep its reconnect and dedupe), `features/review/markdown`, `CLAUDE.md`.

**Consumes (do not edit):** `src/ui`, `src/styles`, the contract and generated types, `features/review/markdown`, `features/flags`, `features/edits` session-token helpers.

**Deliver:**
- **From UX-6:** build every screen from `src/ui` (`Icon`, `Tooltip`, `Button`, `IconButton`, `Badge`, `FreshnessBadge`, `VerdictBadge`, `JobStatusBadge`, `SeverityBadge`, `CountChips`, `SkepticMark`, `HumanMark`, `OriginMark`, `Sha`, `ExternalLink`, `RelativeTime`, `Dialog`, `Tabs`, `Kbd`, `EmptyState`, `useShortcut`), with no inline colours. For the queue screen (drop its duplicate PR input, the header has one, and use `parsePrReference` with `Meta.githubUrl` instead of the hard-coded netspring URL in `features/jobs/pr-input.test.ts` and `QueueScreen`), the jobs screens, and the shortcuts `j`, `k`, `r` on the queue: replace the inline styles and delete the matching rules from `styles/legacy.css` (UX-7 and UX-8 each remove only their own screens' rules: whoever merges second resolves the file).
- **From FIX-23:** `PrsController.PrSummary` sends `findingCounts` (open and regressed per severity, as the contract has it), so the queue stops making one findings request per PR. An API test on the real shape.
- **Queue:** the table of UX §1.1 with freshness filter tabs and counts, Status, Verdict, Findings chips, Last run (age, cost, runs, tooltip with model, effort and job), and a `SplitButton` whose primary action follows `review.next` (Review, Re-review, Carry forward, Sync, View). Rows 32 px, `j`/`k`/`Enter`/`r` shortcuts. The PR input navigates through the router.
- **Review history** (P1): a popover from Last run listing `/api/prs/{n}/reviews` (kind, date, head as `Sha`, model, effort, cost, verdict, the context as plain text, Skeptic or file log).
- **`StartReviewDialog`** (exported): model and effort pickers (defaults from the last run), "Context for this review" with a 2,000-character counter, the head it will review, the estimated cost range, submit through `POST /api/jobs` with `params.context`. A 400 shows the problem's text.
- **`CarryForwardDialog`** (exported): says what will happen (no AI, a `human pass` entry, the new head, findings re-mapped), shows the rebase verdict, enqueues `CARRY_FORWARD`.
- **Jobs list:** type icon, PR, status badge, model and effort, turns, tokens, cost, duration, started, each with a tooltip, filters by status and type.
- **Job detail:** a stage timeline (bars by duration, failed stage red, tooltips with times), the outcome as untrusted text, the live trace, then denials, canary and replay misses as sections with counts.
- **`LiveTrace`** (exported, for UX-9): the header counters of UX §4 (turns, tool calls, distinct files read, submissions by kind, tokens, cost with "est." until final, budget, elapsed) and the step list (turn, tool icon, tool, target, outcome, Skeptic mark on submissions linking to the PR's finding), auto-follow with a "jump to latest" when the user scrolls up, a step's full input and result from `/api/jobs/{id}/trace` on click in a `<pre>`, capped at 4 KB. Works from `recentEvents` plus SSE, and for a finished job from the events alone.
- All PR, trace, job and review text as text nodes. Commit SHAs and PR numbers through `Sha` and `ExternalLink`. No inline styles in owned files except computed geometry.
- `mocks/prs.ts` and `mocks/jobs.ts`: a PR in every freshness state, a running review emitting `TraceStep` events over the mock SSE, a finished one, a carry forward.

**Acceptance:**
- Vitest with MSW: the primary action per `next`, filter counts, history popover, the dialog sends `context` and shows a 400, carry-forward confirms and enqueues, jobs list fields and tooltips, the stage timeline, `LiveTrace` counters and steps from a recorded sequence, reconnect without duplicate steps, the estimate replaced by the final cost.
- Hostile text inert: a PR title, a trace target and a finding title holding HTML, `javascript:` links, ANSI escapes and bidi characters render as text.
- Playwright on the production build: the queue in both themes, start a review with context, watch the mock trace advance on the job page, no CSP violations.

**Checks:** `bin/check`, `cd frontend && yarn e2e`, `bin/check-ownership UX-7`.

**Report:** what was built, deviations, contract change requests, follow-ups.
