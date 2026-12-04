---
id: UI-2
milestone: M1
depends: [FND-5]
module: ui-review
owns:
  - "frontend/src/routes/prs*.tsx"
  - "frontend/src/routes/prs/**"
  - "frontend/src/features/review/**"
  - "frontend/src/mocks/findings.ts"
  - "frontend/e2e/**"
  - "frontend/playwright.config.ts"
  - "frontend/package.json"
  - "frontend/yarn.lock"
  - "frontend/src/test-setup.ts" # granted by the coordinator for jest-dom
  - "frontend/src/vite-env.d.ts"
  - "frontend/src/vitest-env.d.ts"
  - "frontend/vitest.config.ts"
sec: true
status: ready
---

**Goal:** show a review safely: a sanitised Markdown renderer for untrusted text, the rendered review file, the findings list and a finding panel, plus the browser test that proves the CSP holds.

**Read:** DESIGN §7.7, §11.2, §11.4, §13, §14, IMPLEMENTATION §2-5 and §8, `spikes/s2/REPORT.md` (CSP decision and the Playwright approach), `CLAUDE.md`.

**Consumes (do not edit):** `contracts/openapi.yaml` (`/api/prs/{n}`, `/review-file`, `/findings`, `/api/findings/{key}`), `contracts/csp.txt`, `src/features/flags`, `src/api`.

**Deliver:**

- `features/review/markdown`: a renderer with raw HTML off, no remote images (images only from `data:` or same origin, otherwise shown as a link), link targets shown in full next to the text, `rel="noopener noreferrer"`, no `javascript:` or `data:` links. Use a library already in `package.json` if one fits, otherwise add one (you own `package.json` for this WP).
- PR route `/prs/$number`: summary, rendered review file, findings list grouped by severity with status, and a finding panel (description, `Where`, anchors, flow steps, origin).
- MSW handlers in `src/mocks/findings.ts`.
- Playwright (`@playwright/test` as a dev dependency) in `frontend/e2e/`: build the app, serve `dist/` with a tiny static server that sends the `Content-Security-Policy` header read from `contracts/csp.txt`, load the PR page against mocks, and assert zero CSP violations (listen for `securitypolicyviolation` and console errors). A second case serves the same build with `'unsafe-inline'` removed from `style-src` and asserts violations do occur, so the test proves the policy is needed and enforced. A third asserts a remote image in review text never loads (no request leaves).
- `yarn e2e` script, not part of `yarn test`. `bin/check` is the coordinator's: say in your report how to add it.

**Acceptance:**

- Sanitiser tests with hostile inputs: raw HTML, `<script>`, `javascript:` links, remote images, reference-style links, autolinks, HTML entities, very long lines.
- The three Playwright cases pass with `yarn e2e`.
- No `dangerouslySetInnerHTML` outside the sanitiser, and there only on its own output if unavoidable.
- `yarn lint`, `yarn prettier`, `yarn ts-lint`, `yarn test` pass.

**Out of scope:** editing findings (UI-6), the diff (UI-3), the jobs screens (UI-1).

**Checks:** `cd frontend && yarn lint && yarn prettier && yarn ts-lint && yarn test && yarn e2e`, `bin/check`, `bin/check-ownership UI-2`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
