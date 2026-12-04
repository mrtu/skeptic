---
id: UI-1
milestone: M1
depends: [FND-5]
module: ui-jobs
owns:
  - "frontend/src/routes/index.tsx"
  - "frontend/src/routes/jobs*.tsx"
  - "frontend/src/routes/jobs/**"
  - "frontend/src/features/jobs/**"
  - "frontend/src/mocks/jobs.ts"
  - "frontend/src/mocks/prs.ts"
sec: false
status: ready
---

**Goal:** the queue and job screens: open a PR by number or URL, start a review, watch progress live, and inspect the trace, denials, canary results and replay misses.

**Read:** DESIGN §5, §7.6, §11.1, §11.4, §13, §16, IMPLEMENTATION §2-5 and §8, `frontend/README.md` if present, `CLAUDE.md`.

**Consumes (do not edit):** `contracts/openapi.yaml` (generated types in `src/api/schema.d.ts`: `/api/prs`, `/api/jobs`, `/api/jobs/{id}`, `/events` SSE, `/trace`, `/canary`, `/replay-misses`, `/cancel`, `/resume`), `src/features/flags`, the session token handling in `src/api`.

**Deliver:**

- Queue screen at `/`: open by PR number or GitHub URL (parsed and validated locally), list of PRs with head, last job and status, start a review with an effort choice.
- Jobs list and job detail at `/jobs` and `/jobs/$id`: state, stages, cost, live progress over SSE with reconnect, cancel and resume.
- Trace viewer: paged by byte offset from `/trace`, tool calls collapsed, text rendered as plain text (no Markdown, no HTML), so untrusted output can't inject anything.
- Panels for permission denials, canary results and replay misses.
- MSW handlers for these endpoints in `src/mocks/jobs.ts` and `src/mocks/prs.ts`, including an SSE stream.

**Acceptance:**

- Vitest with MSW: open by number and URL (and rejection of other hosts), start, live progress, cancel, resume, trace paging, empty and error states.
- No `dangerouslySetInnerHTML`.
- `yarn lint`, `yarn prettier`, `yarn ts-lint`, `yarn test` pass.

**Out of scope:** the review file view and findings (UI-2), the diff (UI-3). Do not edit `package.json`: ask in your report if you need a dependency.

**Checks:** `cd frontend && yarn lint && yarn prettier && yarn ts-lint && yarn test`, `bin/check`, `bin/check-ownership UI-1`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
