---
id: UI-6
milestone: M2
depends: [UI-2]
module: frontend
owns:
  - "frontend/src/features/edits/**"
  - "frontend/src/mocks/edits.ts"
sec: false
status: ready
---

**Goal:** human edits of findings in the UI (DESIGN §7.8, §11.2 Finding panel): accept, void, change severity, edit, add, export, with the pending state visible.

**Read:** DESIGN §4, §7.8, §11, `contracts/openapi.yaml` (`/api/prs/{n}/findings`, `/api/findings/{key}`, `/api/prs/{n}/export`, `/api/prs/{n}/review-file`), `features/review` (finding list and panel, sanitiser), `CLAUDE.md`.

**Consumes (do not edit):** the OpenAPI contract and generated types, `features/review`. Endpoints arrive in APP-3: build against MSW mocks from the contract. Integrate into the finding panel through a small exported component or hook; if `features/review` needs a hook point, ask in your report and render beside it meanwhile.

**Deliver:** actions on a finding (accept a draft, void, change severity, edit title and text, add a finding at a selection), a pending-edits bar with export, export result and errors (lint-failing files are read-only and say why), session token on every mutating call.

**Acceptance:** Vitest with MSW for each action, the pending state, export success and refusal, read-only files, and untrusted text rendered only through the sanitiser. `yarn lint`, `yarn prettier`, `yarn ts-lint` clean.

**Checks:** `bin/check`, `bin/check-ownership UI-6`.
