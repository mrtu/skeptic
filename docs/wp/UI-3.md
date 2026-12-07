---
id: UI-3
milestone: M2
depends: [S2, UI-2]
module: frontend
owns:
  - "frontend/src/features/diff/**"
  - "frontend/src/routes/prs.$number.tsx"
  - "frontend/src/routes/prs/**"
  - "frontend/src/mocks/diff.ts"
  - "frontend/e2e/diff*.spec.ts"
  - "frontend/package.json"
  - "frontend/yarn.lock"
sec: true
status: ready
---

**Goal:** the PR workspace diff (DESIGN §11.2): all files stacked like GitHub, with findings, hints and threads shown in place.

**Read:** DESIGN §11.1-11.4, `spikes/s2/REPORT.md` (choice: light stacked diff, Monaco only for the focused file, and the CSP), `contracts/openapi.yaml` (`/api/prs/{n}`, `/files`, `/diff`, `/findings`, `/hints`, `/threads`, `/viewed`), `contracts/csp.txt`, `frontend/README.md` if present, the existing `features/review` and `features/jobs` code and `src/monaco`, `CLAUDE.md`.

**Consumes (do not edit):** the OpenAPI contract and the generated `src/api` types, `features/review` (sanitised Markdown renderer for finding text: always use it for untrusted text, never `dangerouslySetInnerHTML`). The backend endpoints arrive in APP-3: build against MSW mocks generated from the contract shapes.

**Deliver:**
- File tree with change kind, finding counts and viewed state.
- The stacked diff per the S2 choice: unchanged regions collapsed, split and unified, lazy mounting, Monaco for the focused file.
- View zones under the anchored lines for findings (severity, title, open the finding panel), hints and GitHub threads. Untrusted text through the sanitiser only.
- Viewed state per file, kept until the file's blob changes (`/viewed`).

**Acceptance:**
- Vitest with MSW for the tree, zones, viewed state and the sanitiser being used for every untrusted string.
- Playwright smoke on a 40-file mock PR: loads, scrolls, focuses a file, shows a finding zone, no CSP violations (production build).
- `yarn lint`, `yarn prettier`, `yarn ts-lint` clean.

**Checks:** `bin/check`, `bin/check-ownership UI-3`.
